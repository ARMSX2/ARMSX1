package dev.psxlab.core;

import java.lang.reflect.Array;
import java.util.*;

/**
 * The large arrays (RAM, VRAM, sound RAM) of one in-memory snapshot, cut into pages. A page that is
 * unchanged since the snapshot before it is the same object in both, so a moment costs what changed.
 */
final class PagedArrays {
    /** Arrays below this many elements are copied whole by StateCodec. */
    static final int MINIMUM=4096;
    private static final int ELEMENTS=1024;
    static final class Paged {
        final Object[] pages;final int length;
        Paged(int length){this.length=length;pages=new Object[(length+ELEMENTS-1)/ELEMENTS];}
        void into(Object target){
            if(Array.getLength(target)!=length)throw new IllegalArgumentException("Snapshot array length differs");
            for(int i=0;i<pages.length;i++)System.arraycopy(pages[i],0,target,i*ELEMENTS,Array.getLength(pages[i]));
        }
    }
    private final List<Paged> previous,all=new ArrayList<>();
    PagedArrays(PagedArrays previous){this.previous=previous==null?Collections.emptyList():previous.all;}
    /** Snapshots visit the same arrays in the same order, so the n-th here is compared with the n-th before. */
    Paged keep(Object live){
        int length=Array.getLength(live);Paged paged=new Paged(length),old=all.size()<previous.size()?previous.get(all.size()):null;
        if(old!=null&&(old.length!=length||old.pages[0].getClass()!=live.getClass()))old=null;
        for(int i=0;i<paged.pages.length;i++){
            int at=i*ELEMENTS,count=Math.min(ELEMENTS,length-at);
            if(old!=null&&same(live,at,old.pages[i],count))paged.pages[i]=old.pages[i];
            else System.arraycopy(live,at,paged.pages[i]=Array.newInstance(live.getClass().getComponentType(),count),0,count);
        }
        all.add(paged);return paged;
    }
    /** Memory that only this snapshot, not its neighbour, is holding. */
    long bytesNotIn(PagedArrays neighbour){
        long bytes=0;
        for(int n=0;n<all.size();n++){Object[] mine=all.get(n).pages,theirs=neighbour==null||n>=neighbour.all.size()?null:neighbour.all.get(n).pages;
            for(int i=0;i<mine.length;i++)if(theirs==null||i>=theirs.length||mine[i]!=theirs[i])bytes+=bytes(mine[i]);}
        return bytes;
    }
    private static long bytes(Object page){int width=page instanceof byte[]||page instanceof boolean[]?1:page instanceof short[]?2:page instanceof long[]?8:4;return (long)Array.getLength(page)*width+16;}
    private static boolean same(Object live,int at,Object page,int count){
        if(live instanceof byte[]){byte[] a=(byte[])live,b=(byte[])page;for(int i=0;i<count;i++)if(a[at+i]!=b[i])return false;return true;}
        if(live instanceof int[]){int[] a=(int[])live,b=(int[])page;for(int i=0;i<count;i++)if(a[at+i]!=b[i])return false;return true;}
        if(live instanceof short[]){short[] a=(short[])live,b=(short[])page;for(int i=0;i<count;i++)if(a[at+i]!=b[i])return false;return true;}
        return false;
    }
}
