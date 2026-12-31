package dev.psxlab.core;

import java.io.IOException;

/** One moment of a running machine, kept in memory and put back into that same machine. VM thread only. */
final class MachineSnapshot {
    final long clock;
    final PagedArrays arrays;
    private final StateCodec.Node[] nodes;
    private final PagedArrays.Paged sound;
    private final int[] geometry;
    /** previous shares the memory that has not changed since; it may be null. */
    MachineSnapshot(Cpu cpu,Bus bus,Gpu gpu,MachineSnapshot previous)throws IOException{
        bus.prepareSnapshot();bus.spu.flushAudio();gpu.prepareSnapshot();
        clock=cpu.instructions;arrays=new PagedArrays(previous==null?null:previous.arrays);
        Object[] roots=SaveState.roots(cpu,bus,gpu);nodes=new StateCodec.Node[roots.length];
        try{for(int i=0;i<roots.length;i++)nodes[i]=StateCodec.capture(roots[i],arrays);}
        catch(ReflectiveOperationException e){throw new IOException("Could not capture device state",e);}
        byte[] spu=bus.spu.snapshotNative();sound=spu.length==0?null:arrays.keep(spu);
        geometry=cpu.gte.nativeExecution()?cpu.gte.nativeState().clone():null;
    }
    /** The snapshot stays usable. The CPU core imports its registers before every run, so it can stay open. */
    void restore(Cpu cpu,Bus bus,Gpu gpu)throws IOException{
        bus.prepareSnapshot();bus.spu.flushAudio();gpu.prepareSnapshot();
        try{
            Object[] roots=SaveState.roots(cpu,bus,gpu);for(int i=0;i<roots.length;i++)StateCodec.apply(nodes[i],roots[i]);
            if(geometry!=null)System.arraycopy(geometry,0,cpu.gte.nativeState(),0,geometry.length);
            byte[] spu=new byte[sound==null?0:sound.length];if(sound!=null)sound.into(spu);
            bus.spu.restoreNative(spu);bus.sio0.restored();bus.restoreSnapshotMemory();gpu.restoreSnapshot();
        }catch(ReflectiveOperationException e){throw new IOException("Could not restore device state",e);}
    }
}
