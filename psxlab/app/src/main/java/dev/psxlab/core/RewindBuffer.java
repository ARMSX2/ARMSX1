package dev.psxlab.core;

import java.io.IOException;
import java.util.ArrayDeque;

/** The last moments of a running game, newest last, to step back through. VM thread only, except the sizes. */
public final class RewindBuffer {
    /** Reflection nodes and small arrays of one moment, beside its pages. */
    private static final long OVERHEAD=96*1024;
    private final ArrayDeque<MachineSnapshot> moments=new ArrayDeque<>();
    private final long budget;
    private int limit=20,interval=30,fields;
    private volatile long held;
    private volatile int count;
    public RewindBuffer(long budget){this.budget=budget;}
    public void configure(int seconds,int frequency,double fps){
        int each=Math.max(1,Math.min(8,frequency));limit=Math.max(1,Math.min(60,seconds))*each;interval=Math.max(1,(int)Math.round(fps/each));
        while(moments.size()>limit)dropOldest();
    }
    /** One call per emulated field. */
    public void field(Cpu cpu,Bus bus,Gpu gpu)throws IOException{if(++fields>=interval){fields=0;capture(cpu,bus,gpu);}}
    void capture(Cpu cpu,Bus bus,Gpu gpu)throws IOException{
        MachineSnapshot before=moments.peekLast(),moment=new MachineSnapshot(cpu,bus,gpu,before);
        moments.addLast(moment);held+=OVERHEAD+moment.arrays.bytesNotIn(before==null?null:before.arrays);
        while(moments.size()>limit||held>budget&&moments.size()>1)dropOldest();
        count=moments.size();
    }
    private void dropOldest(){MachineSnapshot gone=moments.removeFirst(),next=moments.peekFirst();held-=OVERHEAD+gone.arrays.bytesNotIn(next==null?null:next.arrays);count=moments.size();}
    /** Puts the machine back to the moment before this one; at the oldest it stays there. False with no history. */
    public boolean stepBack(Cpu cpu,Bus bus,Gpu gpu)throws IOException{
        if(moments.isEmpty())return false;
        // A picture taken an instant ago would be a step that seems to do nothing.
        if(moments.size()>1&&fields*2<interval)dropNewest();
        MachineSnapshot moment=moments.peekLast();
        // It stays in the list, so with no play since then the next step goes to the one before it.
        moment.restore(cpu,bus,gpu);fields=0;return true;
    }
    private void dropNewest(){MachineSnapshot gone=moments.removeLast(),before=moments.peekLast();held-=OVERHEAD+gone.arrays.bytesNotIn(before==null?null:before.arrays);count=moments.size();}
    public void clear(){moments.clear();held=0;count=0;fields=0;}
    public int moments(){return count;}
    public long bytesHeld(){return held;}
    /** What one moment is costing in this game, or 0 before there are enough to tell. */
    public long bytesPerMoment(){int n=count;return n<4?0:held/n;}
}
