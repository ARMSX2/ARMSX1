package dev.psxlab.core;

import java.io.IOException;
import java.lang.reflect.Array;
import java.util.*;

/**
 * Runahead: after a real field the machine is held, played on for a few silent fields with the buttons as
 * they are now, shown, and put back. The picture answers a press that many fields sooner; the game itself
 * never notices. VM thread only. Everything is copied into the same buffers every field.
 */
public final class RunAhead {
    public static final int MAXIMUM=5;
    /** Whole copies in buffers that are used again. Memory held elsewhere is left out. */
    private static final class Buffers implements StateCodec.Arrays {
        private static final StateCodec.Held ELSEWHERE=target->{};
        private final List<Object> copies=new ArrayList<>();private Object[] elsewhere;private int next;
        void start(Object... elsewhere){this.elsewhere=elsewhere;next=0;}
        @Override public StateCodec.Held keep(Object live){
            for(Object other:elsewhere)if(other==live)return ELSEWHERE;
            int length=Array.getLength(live);if(next==copies.size())copies.add(null);
            Object copy=copies.get(next);if(copy==null||copy.getClass()!=live.getClass()||Array.getLength(copy)!=length)copies.set(next,copy=Array.newInstance(live.getClass().getComponentType(),length));
            next++;System.arraycopy(live,0,copy,0,length);Object held=copy;return target->System.arraycopy(held,0,target,0,length);
        }
    }
    private final Buffers buffers=new Buffers();
    private final StateCodec.Node[] nodes=new StateCodec.Node[10];
    private byte[] sound;
    private int[] geometry;
    /** Call when a field is complete. Sound made from here on is dropped until end(). */
    public void begin(Cpu cpu,Bus bus,Gpu gpu,PadState... pads)throws IOException{
        bus.hold();gpu.hold();bus.spu.flushAudio();
        Object[] roots=SaveState.roots(cpu,bus,gpu);buffers.start(gpu.heldElsewhere(),bus.heldElsewhere());
        try{for(int i=0;i<roots.length;i++)nodes[i]=StateCodec.capture(roots[i],buffers);}
        catch(ReflectiveOperationException e){throw new IOException("Could not capture device state",e);}
        sound=bus.spu.snapshotNative(sound);
        if(cpu.gte.nativeExecution()){int[] live=cpu.gte.nativeState();if(geometry==null)geometry=new int[live.length];System.arraycopy(live,0,geometry,0,live.length);}
        bus.spu.silence(true);for(PadState pad:pads)pad.holdMotion(false);
    }
    /** Puts everything back as it was at begin(). Drawing already queued, the shown picture included, is unaffected. */
    public void end(Cpu cpu,Bus bus,Gpu gpu,PadState... pads)throws IOException{
        gpu.release();
        try{Object[] roots=SaveState.roots(cpu,bus,gpu);for(int i=0;i<roots.length;i++)StateCodec.apply(nodes[i],roots[i]);}
        catch(ReflectiveOperationException e){throw new IOException("Could not restore device state",e);}
        if(cpu.gte.nativeExecution())System.arraycopy(geometry,0,cpu.gte.nativeState(),0,geometry.length);
        bus.spu.restoreNative(sound);bus.spu.silence(false);bus.release();for(PadState pad:pads)pad.holdMotion(true);
    }
}
