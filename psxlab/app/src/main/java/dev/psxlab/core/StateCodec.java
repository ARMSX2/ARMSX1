package dev.psxlab.core;

import java.io.*;
import java.lang.reflect.*;
import java.util.*;

/** Versioned field snapshots, restricted to our device state. No Java object deserialization. */
final class StateCodec {
    private static final Map<String,Set<String>> SKIP=new HashMap<>();
    static {
        // recompile only says which CPU core the settings picked for this session.
        skip(Cpu.class,"nativeCpu","bus","gte","overclock","recompile");
        skip(Bus.class,"nativeMemory","heldMemory","latchEvent","instructionWords","instructionValid","gpu","dma","mdec","spu","timers","cdrom","sio0","nativeCores","bios");
        // Frame generation is host presentation only (planner history, worker flags, the software sink), never machine state.
        // ignoredLogged only remembers which ignored commands were already written to the log.
        skip(Gpu.class,"heldVram","held","heldReads","packetSources","drawSources","wordSource","ignoredLogged","frameGeneration","frameGenerationEnabled","frameGenerationLimit","frameGenerationFailure","generatedPresented","frameGenerationCadence","frameGenerationMultiple","frameGenerationPal","frameGenerationActive","cpuFrameGeneration","softwareFrameSink","presentsWaiting","generationBehind","generatedSkipped","replayRecorder","replayDisplay","replayFrame","textures","presentedWindow","windowHardware","windowVulkan","textureConfiguration","textureStatus","textureMetrics","nextNativeSnapshot","lastNativeTiming","performanceEnabled","performanceTriangles","performanceRectangles","performanceLines","performance","journal","worker","raster","hardware","hardwareDrawing","internalScale","presentationMode","renderer","failure","diagnosticsEnabled","diagnosticQueueWait","diagnosticDraw","diagnosticScanout","vulkan","readSynchronized","softwareVramRevision","vulkanFrames","highRefresh","presentationDecision","presentationRate","shaderAspect","blackPresented","shaderSubframes","displayVsync","baseVulkanOutput","shaderPresenterFailed","displayStretch","displayInteger","displayCrop","staleTopLines","baseRenderer","shaderPresenterError","workerTid","primitives","queueFullNanos","drawNanos","displayWaitNanos","displayConvertNanos","displayPresentNanos","displayPresentCpuNanos","displays","worstPresent","vramDirty","readbackSyncs","readbackSkips","readbackWaitNanos","slowReadback","failureReported","submittedDrawBatches","batchedPrimitives");
        skip(Dma.class,"traceTransfers","traceSequence","performanceEnabled","performanceWords","journal","linkedYields","linkedLastAddress","linkedLastHeader");
        skip(Spu.class,"nativeCore","silent","sink","output");
        skip(Gte.class,"nativeCore","widescreen","projectionScale");
        skip(NativeGte.class,"projectionScale");
        skip(ReferenceGte.class,"projectionScale");
        skip(Mdec.class,"nativeIdct","dcOnlyBlocks","nativeIdctBlocks");
        skip(CdRom.class,"disc","xaSink","recentCommands","recentWrites","lastMediaError","cddaSectors","cddaFrames","dataSectors","lostSectors","overwrittenReads","lastLostLba","lastOverwriteLba");
        skip(SerialPad.class,"state","reloadPolls");
        // Whether a multitap is plugged in is a setting, like the controller types.
        skip(Sio0.class,"taps");
        // changedFrame only tells the host which frame its change callback is about.
        skip(MemoryCard.class,"data","changed","changedFrame");
    }
    private static void skip(Class<?> type,String... names){SKIP.put(type.getName(),new HashSet<>(java.util.Arrays.asList(names)));}
    /** Runahead asks for every device's fields each frame; looking them up is the slow part. */
    private static final Map<Class<?>,List<Field>> FIELDS=new java.util.concurrent.ConcurrentHashMap<>();
    private static List<Field> fields(Class<?> c){return FIELDS.computeIfAbsent(c,StateCodec::findFields);}
    private static List<Field> findFields(Class<?> c){
        ArrayList<Field> result=new ArrayList<>();
        for(Field f:c.getDeclaredFields())if(!Modifier.isStatic(f.getModifiers()) && !f.isSynthetic() && !f.getName().equals("bus") && !f.getName().equals("traceSink") && !SKIP.getOrDefault(c.getName(),Collections.emptySet()).contains(f.getName())){f.setAccessible(true);result.add(f);}
        result.sort(Comparator.comparing(Field::getName));return result;
    }
    static final class Node {final int kind;String type;Object scalar;ArrayList<Node> items;TreeMap<String,Node> fields;Node(int k){kind=k;}}
    /** Where an in-memory snapshot keeps its large arrays (kind 10); such nodes are never written to a file. */
    interface Arrays {Held keep(Object live);}
    interface Held {void into(Object target);}
    /** Arrays below this many elements are copied whole into their node. */
    static final int LARGE=4096;
    static Node capture(Object value)throws ReflectiveOperationException,IOException{return capture(value,null);}
    static Node capture(Object value,Arrays pages)throws ReflectiveOperationException,IOException{
        if(value==null)return new Node(0);
        Node n;
        if(value instanceof Integer){n=new Node(1);n.scalar=value;}else if(value instanceof Long){n=new Node(2);n.scalar=value;}else if(value instanceof Boolean){n=new Node(3);n.scalar=value;}
        else if(value instanceof Byte){n=new Node(4);n.scalar=value;}else if(value instanceof Short){n=new Node(5);n.scalar=value;}else if(value instanceof String){n=new Node(6);n.scalar=value;}
        else if(value.getClass().isArray()){n=new Node(7);Class<?> component=value.getClass().getComponentType();n.type=component.getName();if(component.isPrimitive()&&pages!=null&&Array.getLength(value)>=LARGE){n=new Node(10);n.scalar=pages.keep(value);}else if(component.isPrimitive()){n.scalar=Array.newInstance(component,Array.getLength(value));System.arraycopy(value,0,n.scalar,0,Array.getLength(value));}else{n.items=new ArrayList<>();for(int i=0;i<Array.getLength(value);i++)n.items.add(capture(Array.get(value,i),pages));}}
        else if(value instanceof ArrayDeque<?>){n=new Node(8);n.items=new ArrayList<>();for(Object item:(ArrayDeque<?>)value)n.items.add(capture(item,pages));}
        else{
            if(!value.getClass().getName().startsWith("dev.psxlab.core."))throw new IOException("Unsupported state object "+value.getClass().getName());
            n=new Node(9);n.type=value.getClass().getName();n.fields=new TreeMap<>();for(Field f:fields(value.getClass()))n.fields.put(f.getName(),capture(f.get(value),pages));
        }
        return n;
    }
    static void write(DataOutput out,Node n)throws IOException{
        out.writeByte(n.kind);
        switch(n.kind){case 0:break;case 1:out.writeInt((int)n.scalar);break;case 2:out.writeLong((long)n.scalar);break;case 3:out.writeBoolean((boolean)n.scalar);break;case 4:out.writeByte((byte)n.scalar);break;case 5:out.writeShort((short)n.scalar);break;case 6:out.writeUTF((String)n.scalar);break;
            case 7:out.writeUTF(n.type);if(n.scalar!=null){out.writeInt(Array.getLength(n.scalar));switch(n.type){case "byte":out.write((byte[])n.scalar);break;case "int":for(int v:(int[])n.scalar)out.writeInt(v);break;case "long":for(long v:(long[])n.scalar)out.writeLong(v);break;case "short":for(short v:(short[])n.scalar)out.writeShort(v);break;case "boolean":for(boolean v:(boolean[])n.scalar)out.writeBoolean(v);break;default:throw new IOException("Unsupported primitive array");}break;} // fall through
            case 8:out.writeInt(n.items.size());for(Node item:n.items)write(out,item);break;
            case 9:out.writeUTF(n.type);out.writeInt(n.fields.size());for(Map.Entry<String,Node> f:n.fields.entrySet()){out.writeUTF(f.getKey());write(out,f.getValue());}break;
            default:throw new IOException("Unknown state node");}
    }
    static Node read(DataInput in,int depth,int[] budget)throws IOException{
        if(depth>32 || --budget[0]<0)throw new IOException("State exceeds structural limit");Node n=new Node(in.readUnsignedByte());
        switch(n.kind){case 0:break;case 1:n.scalar=in.readInt();break;case 2:n.scalar=in.readLong();break;case 3:n.scalar=in.readBoolean();break;case 4:n.scalar=in.readByte();break;case 5:n.scalar=in.readShort();break;case 6:n.scalar=in.readUTF();break;
            case 7:n.type=in.readUTF();Class<?> component=primitive(n.type);if(component!=null){int count=in.readInt();if(count<0||count>3*1024*1024)throw new IOException("Invalid state array");n.scalar=Array.newInstance(component,count);switch(n.type){case "byte":in.readFully((byte[])n.scalar);break;case "int":{int[] a=(int[])n.scalar;for(int i=0;i<count;i++)a[i]=in.readInt();break;}case "long":{long[] a=(long[])n.scalar;for(int i=0;i<count;i++)a[i]=in.readLong();break;}case "short":{short[] a=(short[])n.scalar;for(int i=0;i<count;i++)a[i]=in.readShort();break;}case "boolean":{boolean[] a=(boolean[])n.scalar;for(int i=0;i<count;i++)a[i]=in.readBoolean();break;}}break;} // fall through
            case 8:{int count=in.readInt();if(count<0 || count>3*1024*1024 || count>budget[0])throw new IOException("Invalid state array");n.items=new ArrayList<>(count);for(int i=0;i<count;i++)n.items.add(read(in,depth+1,budget));break;}
            case 9:{n.type=in.readUTF();int count=in.readInt();if(count<0||count>256)throw new IOException("Invalid state object");n.fields=new TreeMap<>();for(int i=0;i<count;i++){String key=in.readUTF();if(n.fields.put(key,read(in,depth+1,budget))!=null)throw new IOException("Duplicate state field");}break;}
            default:throw new IOException("Unknown state node");}
        return n;
    }
    private static int integer(Node n,String key){return (int)n.fields.get(key).scalar;}
    private static Class<?> primitive(String type){switch(type){case "byte":return byte.class;case "int":return int.class;case "long":return long.class;case "short":return short.class;case "boolean":return boolean.class;default:return null;}}
    private static Object construct(Node n)throws ReflectiveOperationException,IOException{
        Class<?> type;
        switch(n.type){
            case "dev.psxlab.core.CdRom$Event":type=Class.forName(n.type);return make(type,new Class[]{int.class,int.class,int[].class},integer(n,"ticks"),integer(n,"irq"),apply(n.fields.get("bytes"),null));
            case "dev.psxlab.core.Mdec$Output":type=Class.forName(n.type);return make(type,new Class[]{int[].class,int.class,int.class},apply(n.fields.get("words"),null),integer(n,"block"),integer(n,"depth"));
            case "dev.psxlab.core.Dma$OutputTransfer":type=Class.forName(n.type);return make(type,new Class[]{int.class,int.class,int.class},integer(n,"address"),integer(n,"words"),integer(n,"control"));
            case "dev.psxlab.core.Dma$SpuRequest":type=Class.forName(n.type);return make(type,new Class[]{int.class,int.class,int.class,int.class},integer(n,"address"),integer(n,"remaining"),integer(n,"blockWords"),integer(n,"control"));
            case "dev.psxlab.core.Dma$Chopped":type=Class.forName(n.type);return make(type,new Class[]{int.class,int.class,int.class,int.class},integer(n,"address"),integer(n,"remaining"),integer(n,"control"),integer(n,"wordCycles"));
            default:throw new IOException("State object cannot be constructed: "+n.type);
        }
    }
    private static Object make(Class<?> c,Class<?>[] types,Object... args)throws ReflectiveOperationException{Constructor<?> ctor=c.getDeclaredConstructor(types);ctor.setAccessible(true);return ctor.newInstance(args);}
    @SuppressWarnings({"unchecked","rawtypes"})
    static Object apply(Node n,Object existing)throws ReflectiveOperationException,IOException{
        if(n.kind==0)return null;if(n.kind<=6)return n.scalar;
        if(n.kind==10){((Held)n.scalar).into(existing);return existing;}
        if(n.kind==7){
            if(n.scalar!=null){int count=Array.getLength(n.scalar);Object out=existing!=null && existing.getClass()==n.scalar.getClass() && Array.getLength(existing)==count?existing:Array.newInstance(n.scalar.getClass().getComponentType(),count);System.arraycopy(n.scalar,0,out,0,count);return out;}
            Class<?> component;
            if(existing!=null && existing.getClass().isArray() && existing.getClass().getComponentType().getName().equals(n.type))component=existing.getClass().getComponentType();
            else switch(n.type){case "int":component=int.class;break;case "byte":component=byte.class;break;case "short":component=short.class;break;case "boolean":component=boolean.class;break;case "long":component=long.class;break;default:throw new IOException("Invalid state array type "+n.type);}
            Object out=existing!=null && Array.getLength(existing)==n.items.size()?existing:Array.newInstance(component,n.items.size());
            for(int i=0;i<n.items.size();i++)Array.set(out,i,apply(n.items.get(i),out==existing?Array.get(existing,i):null));return out;
        }
        if(n.kind==8){ArrayDeque out=existing instanceof ArrayDeque?(ArrayDeque)existing:new ArrayDeque();ArrayList<Object> items=new ArrayList<>();for(Node item:n.items)items.add(apply(item,null));out.clear();out.addAll(items);return out;}
        if(existing==null)existing=construct(n);
        if(!existing.getClass().getName().equals(n.type))throw new IOException("State object type mismatch");
        // Version-1 states made before drive mechanics had no operation in flight.
        if(existing instanceof CdRom){
            if(!n.fields.containsKey("spinUpTicks")){Node ticks=new Node(1);ticks.scalar=0;n.fields.put("spinUpTicks",ticks);}
            if(!n.fields.containsKey("shellOpen")){Node opened=new Node(3);opened.scalar=false;n.fields.put("shellOpen",opened);}
            // States from before the locked host FIFO: the FIFO already held the drive's latest sector.
            for(String key:new String[]{"dataSectorSerial","acceptedDataSerial"})if(!n.fields.containsKey(key)){Node serial=new Node(2);serial.scalar=0L;n.fields.put(key,serial);}
            if(!n.fields.containsKey("irqAsserted")){Node asserted=new Node(3);asserted.scalar=(integer(n,"interrupt")&integer(n,"enable")&31)!=0;n.fields.put("irqAsserted",asserted);}
            for(String key:new String[]{"driveTicks","seekTicks","seekTarget","readAfterSeek","explicitSeek","seekReady"})if(!n.fields.containsKey(key)){boolean flag=key.equals("readAfterSeek")||key.equals("explicitSeek")||key.equals("seekReady");Node value=new Node(flag?3:1);value.scalar=flag?Boolean.FALSE:Integer.valueOf(0);n.fields.put(key,value);}
        }
        // Older states could only capture completed GPU lists. No deferred slice
        // was in flight, even when loading into a machine that currently has one.
        if(existing instanceof Dma && !n.fields.containsKey("linkedDelay")){
            Node delay=new Node(1);delay.scalar=0;n.fields.put("linkedDelay",delay);
        }
        // Lists used to complete inside the CHCR write, so none was awaiting completion.
        if(existing instanceof Dma && !n.fields.containsKey("linkedCompletion")){
            Node delay=new Node(1);delay.scalar=0;n.fields.put("linkedCompletion",delay);
        }
        if(existing instanceof Dma && !n.fields.containsKey("spuRequest"))n.fields.put("spuRequest",new Node(0));
        // Legacy output DMA waited for its entire transfer before copying. Its
        // saved delay therefore belongs to one chunk covering all saved words.
        if(n.type.equals("dev.psxlab.core.Dma$OutputTransfer")&&!n.fields.containsKey("chunkWords")){
            Node chunk=new Node(1);chunk.scalar=integer(n,"words");n.fields.put("chunkWords",chunk);
        }
        // States from before the SIO1 model (13 November 2026): the port was not emulated, so
        // it is left as the machine has it, unconfigured.
        if(existing instanceof Bus && !n.fields.containsKey("sio1"))n.fields.put("sio1",capture(((Bus)existing).sio1));
        // States from before the multitap: its extra pads are as this machine has them, and idle.
        if(existing instanceof Sio0)for(Field f:fields(Sio0.class))
            if(Set.of("extraPads","tapNext","tapSlot","tapStep","tapMode").contains(f.getName())&&!n.fields.containsKey(f.getName()))n.fields.put(f.getName(),capture(f.get(existing)));
        if(n.type.equals("dev.psxlab.core.Gpu")){
            // The old submission scratch buffer was smaller. Preserve its words
            // while expanding it to the current capacity; it contains no host handles.
            Node batch=n.fields.get("drawBatch");
            if(batch!=null && batch.kind==7 && batch.scalar instanceof int[] && ((int[])batch.scalar).length==512)
                batch.scalar=java.util.Arrays.copyOf((int[])batch.scalar,2048);
        }
        // Saved fields this engine does not have are dropped. They are host values that builds saved
        // by mistake (the GPU worker's thread id, frame generation, Gpu.ignoredLogged,
        // MemoryCard.changedFrame, Cpu.recompile) or state that is no longer kept, and nothing here
        // would read them; refusing the state for them failed every state from those builds. A field
        // the state lacks is still refused, unless a migration above supplies it.
        List<Field> fs=fields(existing.getClass());Set<String> names=new HashSet<>();List<String> missing=new ArrayList<>();
        for(Field f:fs){names.add(f.getName());if(!n.fields.containsKey(f.getName()))missing.add(f.getName());}
        if(!missing.isEmpty())throw new IOException("State schema differs from this engine: no saved "+existing.getClass().getSimpleName()+"."+String.join(", ",missing));
        n.fields.keySet().retainAll(names);
        // Records are immutable; their constructor already consumed every field.
        if(n.type.equals("dev.psxlab.core.Mdec$Output"))return existing;
        for(Field f:fs){Node value=n.fields.get(f.getName());if(value==null)throw new IOException("Missing state field "+f.getName());Object old=f.get(existing);if(Modifier.isFinal(f.getModifiers()) && old!=null && old.getClass().isArray() && value.kind==7 && Array.getLength(old)!=(value.scalar!=null?Array.getLength(value.scalar):value.items.size()))throw new IOException("Fixed state array length mismatch");Object restored=apply(value,old);if(old!=restored || f.getType().isPrimitive()){
            if(Modifier.isFinal(f.getModifiers()) && f.getType().isPrimitive()){if(!Objects.equals(old,restored))throw new IOException("Immutable state mismatch "+f.getName());}
            else f.set(existing,restored);
        }}return existing;
    }
}
