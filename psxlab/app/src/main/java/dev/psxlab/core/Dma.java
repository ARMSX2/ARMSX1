package dev.psxlab.core;

/** Functional device DMA with scheduled burst chopping.
 * CPU bus stalls, channel arbitration and non-chopped transfer timing remain approximate.
 */
public final class Dma {
    private final Bus bus;
    private final int[][] channels=new int[7][3];
    private final boolean[] running=new boolean[7];
    private final Chopped[] chopped=new Chopped[7];
    private int choppedMask;
    private OutputTransfer mdecOutput;
    private SpuRequest spuRequest;
    // Keep cyclic transfers live so the CPU can repair or cancel the list.
    // Ordinary lists still send their commands atomically, in list order.
    private static final int LINKED_RETRY_CLOCKS=1024,LINKED_MAX_RETRY_CLOCKS=1<<20;
    private int linkedDelay;
    // A finished list must not complete inside the CHCR write. DrawSync
    // callbacks set a flag that the game clears after DrawOTag returns
    // (Valkyrie Profile battles); an immediate IRQ3 is erased by that clear.
    // One clock/word models RAM bus time; GPU drawing time remains approximate.
    private static final int LINKED_COMPLETE_MIN_CLOCKS=1024;
    private int linkedCompletion;
    private long linkedYields;
    private int linkedLastAddress,linkedLastHeader;
    private EngineLog journal;
    public void setJournal(EngineLog value){journal=value;}
    private final java.util.ArrayDeque<int[]> traceTransfers=new java.util.ArrayDeque<>();
    private int traceSequence;
    private void traceTransfer(int ch,int phase){
        if(journal==null||!journal.accepts(EngineLog.INFO)||ch==2||ch==6)return;
        int address=channels[ch][0]&0x1ffffc;
        traceTransfers.addLast(new int[]{++traceSequence,phase,ch,channels[ch][0],channels[ch][1],channels[ch][2],priority,interrupt,bus.cacheIsolated?1:0,
            bus.read32(address),bus.read32((address+4)&0x1ffffc),bus.read32((address+8)&0x1ffffc),bus.read32((address+12)&0x1ffffc)});
        if(traceTransfers.size()>32)traceTransfers.removeFirst();
    }
    public java.util.Map<String,Object> loggingSnapshot(){return java.util.Map.of("columns","sequence, phase (0=start request,1=complete), channel, MADR, BCR, CHCR, DPCR, DICR, CPU cache isolated, four RAM words at MADR","transfers",new java.util.ArrayList<>(traceTransfers));}
    private int priority=0x07654321,interrupt;
    public long choppedTransfers,choppedWindows;
    public boolean performanceEnabled;
    public final long[] performanceWords=new long[7];
    private static final class OutputTransfer {
        int address,words;
        final int control;
        int delay,chunkWords;
        OutputTransfer(int address,int words,int control){this.address=address;this.words=words;this.control=control;delay=words;}
    }
    private static final class SpuRequest {
        int address,remaining,delay;
        final int blockWords,control;
        SpuRequest(int address,int words,int blockWords,int control){this.address=address;remaining=words;this.blockWords=blockWords;this.control=control;}
    }
    private static final class Chopped {
        int address,remaining,window,cpuCycles,wordCycles,delay;
        final int control,step;
        boolean cpuWindow;
        Chopped(int address,int words,int control,int wordCycles){
            this.address=address;remaining=words;this.control=control;step=(control&2)!=0?-4:4;
            window=1<<((control>>>16)&7);cpuCycles=1<<((control>>>20)&7);this.wordCycles=wordCycles;
            delay=Math.min(window,remaining)*wordCycles;
        }
    }
    Dma(Bus bus){this.bus=bus;}
    public void resumeCdrom(){start(3);}
    public void resumeMdec(){start(0);start(1);armMdecOutput();}
    public int read(int address){
        int offset=address-0x1f801080;
        if(offset<0x70){int reg=(offset&15)/4;return reg<3?channels[offset/16][reg]:0;}
        return (offset&~3)==0x70?priority:(offset&~3)==0x74?interrupt:0;
    }
    public void write(int address,int value,int mask){
        int offset=address-0x1f801080;
        if(offset<0x70){int ch=offset/16,reg=(offset&15)/4;if(reg<3){channels[ch][reg]=(channels[ch][reg]&~mask)|(value&mask);if(reg==0)channels[ch][reg]&=0xffffff;if(reg==2){chopped[ch]=null;choppedMask&=~(1<<ch);if(ch==1)mdecOutput=null;if(ch==2)linkedDelay=linkedCompletion=0;if(ch==4)spuRequest=null;start(ch);}}}
        else if((offset&~3)==0x70){priority=(priority&~mask)|(value&mask);for(int ch=0;ch<7;ch++)start(ch);}
        else if((offset&~3)==0x74){int controls=mask&0xffffff;interrupt=(interrupt&~controls)|(value&controls);interrupt&=~(value&mask&0x7f000000);updateInterrupt();}
    }
    private void updateInterrupt(){
        boolean previous=interrupt<0;
        boolean active=(interrupt&0x8000)!=0 || (interrupt&0x800000)!=0 && (interrupt&0x7f000000)!=0;
        if(active){interrupt|=0x80000000;if(!previous)bus.raiseInterrupt(3);}else interrupt&=0x7fffffff;
    }
    private void start(int ch){
        if(running[ch])return;
        running[ch]=true;
        try{transfer(ch);}finally{running[ch]=false;}
    }
    private void transfer(int ch){
        if(chopped[ch]!=null || ch==1 && mdecOutput!=null || ch==2 && (linkedDelay>0 || linkedCompletion>0) || ch==4 && spuRequest!=null)return;
        int control=channels[ch][2],mode=(control>>>9)&3;
        if((priority&(8<<(ch*4)))==0 || (control&0x1000000)==0 || mode==0 && (control&0x10000000)==0)return;
        traceTransfer(ch,0);
        if(ch==5)throw new UnsupportedOperationException("DMA channel "+ch+" is not implemented");
        boolean chopping=(control&0x100)!=0;
        if(chopping && mode!=0)throw new UnsupportedOperationException("DMA chopping is only supported in burst mode");
        int address=channels[ch][0]&0x1ffffc,step=(control&2)!=0?-4:4;
        if(mode==2){
            if(ch!=2 || (control&1)==0)throw new UnsupportedOperationException("Invalid GPU linked-list DMA direction");
            java.util.HashSet<Integer> visited=new java.util.HashSet<>();long sent=0;
            while(true){
                if(!visited.add(address)){
                    // Re-read RAM after yielding. A cycle is neither a host
                    // exception nor a successful DMA completion. The bus moves at most
                    // one word per clock, so a long loop is not resent faster than that;
                    // a fixed retry redrew whole frames hundreds of times per field.
                    linkedDelay=(int)Math.max(LINKED_RETRY_CLOCKS,Math.min(sent,LINKED_MAX_RETRY_CLOCKS));linkedYields++;
                    if(journal!=null && journal.enabled() && (linkedYields<=4 || (linkedYields&(linkedYields-1))==0))
                        journal.event(EngineLog.WARN,"dma.gpu.linked.yield",java.util.Map.of("yields",linkedYields,"last_address",linkedLastAddress,"last_header",Integer.toUnsignedLong(linkedLastHeader),"next_address",channels[2][0],"control",channels[2][2],"resume_clocks",linkedDelay));
                    return;
                }
                int header=bus.read32(address),words=header>>>24;
                linkedLastAddress=address;linkedLastHeader=header;sent+=words+1;
                if(performanceEnabled)performanceWords[2]+=words;
                for(int i=0;i<words;i++){address=(address+4)&0x1ffffc;bus.gpu.write(bus.read32(address),address);}
                // Test the end bit before masking the RAM mirror/address bits.
                if((header&0x800000)!=0){
                    // MADR shows the end marker at once; busy and IRQ3 follow the transfer time.
                    channels[ch][0]=0xffffff;linkedCompletion=(int)Math.max(LINKED_COMPLETE_MIN_CLOCKS,Math.min(sent,LINKED_MAX_RETRY_CLOCKS));return;
                }
                channels[ch][0]=header&0xfffffc;address=header&0x1ffffc;
            }
        }else{
            if(mode>1)throw new UnsupportedOperationException("Reserved DMA synchronization mode");
            long words=channels[ch][1]&65535;if(words==0)words=65536;
            if(mode==1){long blocks=(channels[ch][1]>>>16)&65535;words*=blocks==0?65536:blocks;}
            if(words>1048576)throw new UnsupportedOperationException("DMA transfer exceeds diagnostic limit");
            if(ch==6 && (mode!=0 || (control&1)!=0))throw new UnsupportedOperationException("Unsupported OTC DMA mode");
            if(ch==0){
                if((control&1)==0)throw new UnsupportedOperationException("MDEC input DMA must read RAM");
                if(!bus.mdec.inputRequest())return;
            }
            if(ch==1){
                if((control&1)!=0 || step!=4)throw new UnsupportedOperationException("Unsupported MDEC output DMA direction");
                if(!chopping){
                    // Output DMA must not finish inside the CHCR write. Movie callbacks
                    // publish their in-flight state after starting the transfer.
                    // One clock/word models RAM bus time; decoder stalls/arbitration
                    // remain approximate, as does the synchronous input decoder.
                    mdecOutput=new OutputTransfer(address,(int)words,control);mdecOutput.delay=0;armMdecOutput();return;
                }
                if(!bus.mdec.outputRequest())return;
            }
            if(ch==3){
                if(mode!=0 || (control&1)!=0)throw new UnsupportedOperationException("Unsupported CD-ROM DMA mode");
                // DREQ starts a burst when the sector buffer has data. The DMA
                // word count need not equal a sector; overreads are zero-filled.
                if(bus.cdrom.availableBytes()==0)return;
            }
            if(chopping){
                // Nominal transfer budgets; programmable memory wait states remain approximate.
                int wordCycles=ch==3?40:ch==4?4:1;
                chopped[ch]=new Chopped(address,(int)words,control,wordCycles);choppedMask|=1<<ch;
                channels[ch][2]&=~0x10000000;choppedTransfers++;return;
            }
            if(ch==4 && mode==1){
                int blockWords=channels[ch][1]&65535;if(blockWords==0)blockWords=65536;
                // Request DMA yields while the SPU drains its transfer FIFO.
                // Completing all blocks in the CHCR store can invoke the game's
                // completion callback before it publishes its in-flight state.
                // RAM bus stalls and unusual FIFO/block sizes remain approximate.
                SpuRequest state=new SpuRequest(address,(int)words,blockWords,control);
                transferSpuBlock(state);
                if(state.remaining>0)spuRequest=state;else complete(4);
                return;
            }
            for(long i=0;i<words;i++){
                transferWord(ch,address,control,i==words-1);
                address=(address+step)&0x1ffffc;
            }
            if(mode==1){
                // Request mode decrements BA to zero. Publish completion state
                // before raising IRQ3 so image/movie callbacks do not mistake
                // a finished transfer for outstanding work. Burst BCR is retained.
                channels[ch][0]=address;channels[ch][1]&=65535;
            }
        }
        complete(ch);
    }
    private void transferSpuBlock(SpuRequest state){
        int count=Math.min(state.blockWords,state.remaining),step=(state.control&2)!=0?-4:4;
        for(int i=0;i<count;i++){transferWord(4,state.address,state.control,false);state.address=(state.address+step)&0x1ffffc;}
        state.remaining-=count;state.delay=count*32; // 16 CPU clocks per SPU halfword.
        channels[4][0]=state.address;
        channels[4][1]=(channels[4][1]&65535)|((state.remaining/state.blockWords)<<16);
    }
    private void armMdecOutput(){
        OutputTransfer state=mdecOutput;
        if(state==null||state.chunkWords!=0||!bus.mdec.outputRequest())return;
        int block=channels[1][1]&65535;if(block==0)block=65536;
        state.chunkWords=Math.min(state.words,Math.min(block,bus.mdec.availableWords()));
        state.delay=state.chunkWords;
    }
    private void transferWord(int ch,int address,int control,boolean last){
        if(performanceEnabled)performanceWords[ch]++;
        if(ch==0)bus.mdec.write(bus.read32(address));
        else if(ch==1){int destination=(address+bus.mdec.dmaAddressOffset())&0x1ffffc;bus.dmaWrite32(destination,bus.mdec.read());}
        else if(ch==6)bus.dmaWrite32(address,last?0xffffff:(address-4)&0x1fffff);
        else if(ch==3)bus.dmaWrite32(address,bus.cdrom.readDmaWord());
        else if(ch==4){
            if((control&1)!=0){int word=bus.read32(address);bus.spu.writeTransfer(word&65535);bus.spu.writeTransfer(word>>>16);}
            else bus.dmaWrite32(address,bus.spu.readTransfer()|(bus.spu.readTransfer()<<16));
        }
        else if((control&1)!=0)bus.gpu.write(bus.read32(address),address);else bus.dmaWrite32(address,bus.gpu.read());
    }
    /** Advance DMA/CPU windows without skipping devices or completing the DMA early. */
    public void tick(int cycles){
        int spuElapsed=cycles;
        while(spuRequest!=null && (priority&0x80000)!=0){
            SpuRequest state=spuRequest;
            if(spuElapsed<state.delay){state.delay-=spuElapsed;break;}
            spuElapsed-=state.delay;transferSpuBlock(state);
            if(state.remaining==0){spuRequest=null;complete(4);}
        }
        if(linkedCompletion>0 && (priority&0x800)!=0){
            if(cycles<linkedCompletion)linkedCompletion-=cycles;else{linkedCompletion=0;complete(2);}
        }
        int linkedElapsed=cycles;
        while(linkedDelay>0 && (priority&0x800)!=0){
            if(linkedElapsed<linkedDelay){linkedDelay-=linkedElapsed;break;}
            linkedElapsed-=linkedDelay;linkedDelay=0;start(2);
        }
        int mdecElapsed=cycles;
        while(mdecOutput!=null && (priority&0x80)!=0 && bus.mdec.outputRequest()){
            OutputTransfer state=mdecOutput;
            armMdecOutput();if(state.chunkWords==0)break;
            if(mdecElapsed<state.delay){state.delay-=mdecElapsed;break;}
            mdecElapsed-=state.delay;
            int count=Math.min(state.chunkWords,Math.min(state.words,bus.mdec.availableWords()));
            for(int i=0;i<count;i++){transferWord(1,state.address,state.control,state.words==1);state.address=(state.address+4)&0x1ffffc;state.words--;}
            state.chunkWords=state.delay=0;
            if(((state.control>>>9)&3)==1){
                channels[1][0]=state.address;int block=channels[1][1]&65535;if(block==0)block=65536;
                channels[1][1]=(channels[1][1]&65535)|(((state.words+block-1)/block)<<16);
            }
            if(state.words==0){mdecOutput=null;complete(1);break;}
            armMdecOutput();
        }
        if(choppedMask==0)return;
        for(int ch=0;ch<7;ch++){
            Chopped state=chopped[ch];
            if(state==null || (priority&(8<<(ch*4)))==0)continue;
            int elapsed=cycles;
            while(state!=null && elapsed>=state.delay){
                elapsed-=state.delay;
                if(state.cpuWindow){
                    state.cpuWindow=false;state.delay=Math.min(state.window,state.remaining)*state.wordCycles;
                }else{
                    int count=Math.min(state.window,state.remaining);
                    if(ch==0 && !bus.mdec.inputRequest() || ch==1 && (!bus.mdec.outputRequest() || bus.mdec.availableWords()<count)){
                        state.delay=0;elapsed=0;break;
                    }
                    for(int i=0;i<count;i++){
                        transferWord(ch,state.address,state.control,state.remaining==1);
                        state.address=(state.address+state.step)&0x1ffffc;state.remaining--;
                    }
                    channels[ch][0]=state.address;
                    channels[ch][1]=(channels[ch][1]&0xffff0000)|(state.remaining&65535);
                    choppedWindows++;
                    if(state.remaining==0){chopped[ch]=null;choppedMask&=~(1<<ch);complete(ch);state=null;}
                    else{state.cpuWindow=true;state.delay=state.cpuCycles;}
                }
            }
            if(state!=null)state.delay-=elapsed;
        }
    }
    private void complete(int ch){
        channels[ch][2]&=~0x11000000;
        if((interrupt&0x800000)!=0 && (interrupt&(1<<(16+ch)))!=0)interrupt|=1<<(24+ch);
        updateInterrupt();
        traceTransfer(ch,1);
    }
    int clocksToEvent(){int n=mdecOutput!=null&&(priority&0x80)!=0&&bus.mdec.outputRequest()?Math.max(1,mdecOutput.delay):Integer.MAX_VALUE;if(spuRequest!=null&&(priority&0x80000)!=0)n=Math.min(n,Math.max(1,spuRequest.delay));if(linkedDelay>0&&(priority&0x800)!=0)n=Math.min(n,linkedDelay);if(linkedCompletion>0&&(priority&0x800)!=0)n=Math.min(n,linkedCompletion);for(int ch=0;ch<7;ch++)if(chopped[ch]!=null&&(priority&(8<<(ch*4)))!=0)n=Math.min(n,Math.max(1,chopped[ch].delay));return n;}
    public String diagnostic(){return "DMA chopped="+choppedTransfers+" windows="+choppedWindows+String.format(java.util.Locale.ROOT," active=%02X CD-MADR=%06X BCR=%08X CHCR=%08X; GPU-MADR=%06X CHCR=%08X linked-yields=%d resume=%d last=%06X header=%08X",choppedMask,channels[3][0],channels[3][1],channels[3][2],channels[2][0],channels[2][2],linkedYields,linkedDelay,linkedLastAddress,linkedLastHeader)+"; MDEC FIFO="+bus.mdec.availableWords()+" remaining="+(mdecOutput==null?0:mdecOutput.words)+" chunk="+(mdecOutput==null?0:mdecOutput.chunkWords)+" delay="+(mdecOutput==null?0:mdecOutput.delay);}
}
