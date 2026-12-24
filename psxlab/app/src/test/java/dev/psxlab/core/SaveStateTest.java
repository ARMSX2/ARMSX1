package dev.psxlab.core;
import org.junit.Test;
import static org.junit.Assert.*;
public class SaveStateTest {
    @Test public void olderGpuScratchBuffersLoadWithoutRestoringHostMetrics()throws Exception{
        try(Gpu gpu=new Gpu(false)){
            StateCodec.Node saved=StateCodec.capture(gpu);
            assertFalse(saved.fields.containsKey("submittedDrawBatches"));
            assertFalse(saved.fields.containsKey("batchedPrimitives"));
            int[] old=new int[512];old[0]=42;saved.fields.get("drawBatch").scalar=old;
            StateCodec.apply(saved,gpu);
            int[] restored=(int[])StateCodec.capture(gpu).fields.get("drawBatch").scalar;
            assertEquals(2048,restored.length);assertEquals(42,restored[0]);assertEquals(0,restored[2047]);
        }
    }

    @Test public void frameGenerationHostFieldsStayOutOfStatesAndOlderStatesStillLoad()throws Exception{
        try(Gpu gpu=new Gpu(false)){
            gpu.setSoftwareFrameSink((surface,frame)->{});gpu.configureFrameGeneration(true,0);
            StateCodec.Node saved=StateCodec.capture(gpu);
            for(String field:java.util.List.of("frameGeneration","softwareFrameSink","presentsWaiting","generatedPresented"))assertFalse(field,saved.fields.containsKey(field));
            // A state from a build that saved them still loads.
            StateCodec.Node stale=new StateCodec.Node(2);stale.scalar=5L;saved.fields.put("generatedPresented",stale);
            StateCodec.apply(saved,gpu);
        }
    }
    @Test public void aspectSettingSurvivesLoadsWithoutChangingTheMachineStateSchema()throws Exception{
        try(Gpu gpu=new Gpu(false)){
            Bus bus=new Bus(gpu,new PadState(),false);Cpu cpu=new Cpu(bus);byte[] before=SaveState.capture(cpu,bus,gpu,"aspect");
            cpu.gte.setWidescreen(true,20f/9f);assertArrayEquals(before,SaveState.capture(cpu,bus,gpu,"aspect"));
            SaveState.restore(before,cpu,bus,gpu,"aspect");assertEquals(Gte.projectionScale(true,20f/9f),cpu.gte.projectionScale());
        }
    }
    @Test public void loadingKeepsCurrentMemoryCardContentsInsteadOfRollingBackInGameSaves()throws Exception{
        try(Gpu gpu=new Gpu(false)){
            Bus bus=new Bus(gpu,new PadState(),false);Cpu cpu=new Cpu(bus);
            for(int slot=0;slot<2;slot++)bus.sio0.insertCard(slot,new MemoryCard(MemoryCard.formatted(),null));
            byte[] state=SaveState.capture(cpu,bus,gpu,"cards");
            byte[] latest=MemoryCard.formatted();latest[8192]=42;
            MemoryCard card=new MemoryCard(latest,null);bus.sio0.insertCard(0,card);
            SaveState.restore(state,cpu,bus,gpu,"cards");assertArrayEquals(latest,card.image());
            assertEquals("cards",SaveState.identity(state));
        }
    }
    @Test public void cdStatesFromBeforeTheLockedHostFifoStillLoad()throws Exception{
        try(Gpu g=new Gpu(false)){
            Bus b=new Bus(g,new PadState(),false);
            StateCodec.Node legacy=StateCodec.capture(b.cdrom);
            legacy.fields.remove("dataSectorSerial");legacy.fields.remove("acceptedDataSerial");
            StateCodec.apply(legacy,b.cdrom);
            assertEquals(0L,b.cdrom.dataSnapshot().get("drive_sector_serial"));
            assertEquals(0L,b.cdrom.dataSnapshot().get("accepted_sector_serial"));
        }
    }
    @Test public void oldCdStatesRestoreTheExistingInterruptLevelWithoutANewEdge()throws Exception{
        for(boolean pending:new boolean[]{false,true})try(Gpu g=new Gpu(false)){
            Bus b=new Bus(g,new PadState(),false);b.write16(0x1f801074,4);
            b.cdrom.write(0,1);b.cdrom.write(2,31);b.cdrom.write(0,0);
            if(pending)CdRomTest.command(b,1);
            StateCodec.Node legacy=StateCodec.capture(b.cdrom);legacy.fields.remove("irqAsserted");
            b.write16(0x1f801070,0xfffb);StateCodec.apply(legacy,b.cdrom);b.cdrom.tick(32);
            assertFalse("Restoring a latched CD response must not create a new IRQ edge",b.interruptPending());
            CdRomTest.ack(b);CdRomTest.command(b,1);assertTrue(b.interruptPending());
        }
    }
    @Test public void deferredGpuListSurvivesSaveAndRestore()throws Exception{
        try(Gpu ga=new Gpu(false);Gpu gb=new Gpu(false)){
            Bus a=new Bus(ga,new PadState(),false),b=new Bus(gb,new PadState(),false);Cpu ca=new Cpu(a),cb=new Cpu(b);
            a.write32(0x100,0x100);a.write32(0x1f8010f0,0x07654b21);a.write32(0x1f8010a0,0x100);a.write32(0x1f8010a8,0x01000401);a.dma.tick(123);
            byte[] state=SaveState.capture(ca,a,ga,"dma");SaveState.restore(state,cb,b,gb,"dma");
            assertEquals(901,b.dma.clocksToEvent());assertNotEquals(0,b.read32(0x1f8010a8)&0x1000000);
            b.write32(0x100,0xffffff);b.dma.tick(900);assertNotEquals(0,b.read32(0x1f8010a8)&0x1000000);
            b.dma.tick(1);assertEquals(0xffffff,b.read32(0x1f8010a0));assertNotEquals(0,b.read32(0x1f8010a8)&0x1000000);
            // The finished list now awaits its completion; that must survive a second round trip.
            b.dma.tick(24);byte[] pending=SaveState.capture(cb,b,gb,"dma");SaveState.restore(pending,ca,a,ga,"dma");
            assertEquals(1000,a.dma.clocksToEvent());a.dma.tick(1000);assertEquals(0,a.read32(0x1f8010a8)&0x1000000);
        }
    }
    @Test public void oldDmaStateDefaultsToNoDeferredSlice()throws Exception{
        try(Gpu g=new Gpu(false)){
            Bus b=new Bus(g);StateCodec.Node old=StateCodec.capture(b.dma);old.fields.remove("linkedDelay");old.fields.remove("linkedCompletion");
            b.write32(0x100,0x100);b.write32(0x1f8010f0,0x07654b21);b.write32(0x1f8010a0,0x100);b.write32(0x1f8010a8,0x01000401);
            StateCodec.apply(old,b.dma);assertEquals(Integer.MAX_VALUE,b.dma.clocksToEvent());
        }
    }
    @Test public void reportTimingAndHostThreadIdAreNotSaveState()throws Exception{
        try(Gpu gpu=new Gpu(false)){
            Bus bus=new Bus(gpu,new PadState(),false);Cpu cpu=new Cpu(bus);
            byte[] before=SaveState.capture(cpu,bus,gpu,"timeline");
            gpu.workerTid=4321;gpu.primitives=99;gpu.queueFullNanos=1;gpu.drawNanos=2;gpu.displayWaitNanos=3;gpu.displayConvertNanos=4;gpu.displayPresentNanos=5;gpu.displayPresentCpuNanos=6;gpu.displays=7;
            assertArrayEquals(before,SaveState.capture(cpu,bus,gpu,"timeline"));
            SaveState.restore(before,cpu,bus,gpu,"timeline");assertEquals(4321,gpu.workerTid);
        }
    }
    @Test public void cdReportCountersAreNotSaveState()throws Exception{
        try(Gpu gpu=new Gpu(false)){
            Bus bus=new Bus(gpu,new PadState(),false);Cpu cpu=new Cpu(bus);
            byte[] before=SaveState.capture(cpu,bus,gpu,"cd");
            bus.cdrom.dataSectors=5;bus.cdrom.lostSectors=2;bus.cdrom.overwrittenReads=3;bus.cdrom.lastLostLba=40;bus.cdrom.lastOverwriteLba=41;
            assertArrayEquals(before,SaveState.capture(cpu,bus,gpu,"cd"));
        }
    }
    @Test public void statesThatSavedTheGpuWorkerThreadIdStillLoad()throws Exception{
        try(Gpu gpu=new Gpu(false)){
            StateCodec.Node saved=StateCodec.capture(gpu);saved.fields.put("workerTid",StateCodec.capture(Integer.valueOf(1234)));gpu.workerTid=77;
            StateCodec.apply(saved,gpu);assertEquals(77,gpu.workerTid);
        }
    }
    @Test public void overlayMeasurementsDoNotChangeSaveStateSchemaOrGuestState()throws Exception{
        try(Gpu gpu=new Gpu(false)){
            Bus bus=new Bus(gpu,new PadState(),false);Cpu cpu=new Cpu(bus);
            byte[] before=SaveState.capture(cpu,bus,gpu,"osd");
            gpu.performanceEnabled=true;gpu.performanceTriangles=123;gpu.performanceRectangles=45;gpu.performanceLines=6;
            bus.dma.performanceEnabled=true;bus.dma.performanceWords[2]=789;
            assertArrayEquals(before,SaveState.capture(cpu,bus,gpu,"osd"));
            SaveState.restore(before,cpu,bus,gpu,"osd");assertEquals(123,gpu.performanceTriangles);assertEquals(789,bus.dma.performanceWords[2]);
        }
    }
    private void program(Bus bus){int[] code={0x3c088001,0x8d090200,0,0x25290001,0xad090200,0x08004000,0};for(int i=0;i<code.length;i++)bus.write32(0x10000+i*4,code[i]);}
    @Test public void resumeMatchesUninterruptedCpuRamDevicesAndPendingGpuPacket()throws Exception{
        try(Gpu ga=new Gpu(false);Gpu gb=new Gpu(false)){
            Bus a=new Bus(ga,new PadState(),false),b=new Bus(gb,new PadState(),false);Cpu ca=new Cpu(a),cb=new Cpu(b);program(a);ca.run(10000);a.flushClocks();ga.write(0x0200ff00);ga.write(0);byte[] state=SaveState.capture(ca,a,ga,"game-a");
            ca.run(14000);a.flushClocks();ga.write(8|(8<<16));int[] expectedGpu=ga.snapshot();byte[] expectedRam=a.snapshotRam();
            SaveState.restore(state,cb,b,gb,"game-a");cb.run(14000);b.flushClocks();gb.write(8|(8<<16));
            assertEquals(ca.instructions,cb.instructions);assertEquals(ca.pc,cb.pc);assertArrayEquals(ca.r,cb.r);assertArrayEquals(expectedRam,b.snapshotRam());assertArrayEquals(expectedGpu,gb.snapshot());assertEquals(a.spu.frames,b.spu.frames);assertEquals(ga.vblanks,gb.vblanks);
        }
    }
    @Test public void wrongGameBiosAndCorruptStateAreRejectedBeforeUse()throws Exception{
        try(Gpu gpu=new Gpu(false)){
            Bus bus=new Bus(gpu,new PadState(),false);Cpu cpu=new Cpu(bus);byte[] bytes=SaveState.capture(cpu,bus,gpu,"one");
            try{SaveState.restore(bytes,cpu,bus,gpu,"two");fail();}catch(java.io.IOException expected){assertTrue(expected.getMessage().contains("different game"));}
            bus.bios[10]=1;try{SaveState.restore(bytes,cpu,bus,gpu,"one");fail();}catch(java.io.IOException expected){assertTrue(expected.getMessage().contains("BIOS"));}bus.bios[10]=0;
            bytes[bytes.length/2]^=0x40;try{SaveState.restore(bytes,cpu,bus,gpu,"one");fail();}catch(java.io.IOException expected){}
        }
    }
    /** Host-only fields must never decide whether a state loads. States written while Gpu.ignoredLogged and MemoryCard.changedFrame were captured still load, and neither field is captured now, so states from before they existed load too. */
    @Test public void hostOnlyFieldsDoNotChangeTheStateSchema()throws Exception{
        try(Gpu gpu=new Gpu(false)){
            Bus bus=new Bus(gpu);for(int i=0;i<2;i++)bus.sio0.insertCard(i,new MemoryCard(MemoryCard.formatted(),null));
            StateCodec.Node saved=StateCodec.capture(gpu);assertFalse(saved.fields.containsKey("ignoredLogged"));
            saved.fields.put("ignoredLogged",StateCodec.capture(new boolean[512]));StateCodec.apply(saved,gpu);
            StateCodec.Node pads=StateCodec.capture(bus.sio0);int cards=0;
            for(StateCodec.Node card:pads.fields.get("cards").items){assertFalse(card.fields.containsKey("changedFrame"));card.fields.put("changedFrame",StateCodec.capture(Integer.valueOf(63)));cards++;}
            assertEquals(2,cards);StateCodec.apply(pads,bus.sio0);
        }
    }
    /** States from before the SIO1 model (13 November 2026) have no Bus.sio1; those since 7 November carry Cpu.recompile, which is not saved now. */
    @Test public void statesFromBeforeSio1AndWithCpuRecompileStillLoad()throws Exception{
        try(Gpu gpu=new Gpu(false)){
            Bus bus=new Bus(gpu,new PadState(),false);Cpu cpu=new Cpu(bus);bus.sio1.write(8,2,0x4e);
            StateCodec.Node saved=StateCodec.capture(bus);assertNotNull(saved.fields.remove("sio1"));StateCodec.apply(saved,bus);
            assertEquals(0x4e,bus.sio1.read(8,2));
            StateCodec.Node core=StateCodec.capture(cpu);assertFalse(core.fields.containsKey("recompile"));
            core.fields.put("recompile",StateCodec.capture(Boolean.TRUE));StateCodec.apply(core,cpu);
        }
    }
    @Test public void aStateMissingAFieldIsRefusedByName()throws Exception{
        try(Gpu gpu=new Gpu(false)){
            Bus bus=new Bus(gpu,new PadState(),false);StateCodec.Node saved=StateCodec.capture(bus.sio1);saved.fields.remove("baud");
            try{StateCodec.apply(saved,bus.sio1);fail();}catch(java.io.IOException expected){assertTrue(expected.getMessage(),expected.getMessage().endsWith("Sio1.baud"));}
        }
    }
}
