package com.neurofusion.ai;
import org.junit.Test;
import static org.junit.Assert.*;
public class CpuProbeTest {
 @Test public void exactChecksum(){int[] a=new int[65536]; assertEquals(CpuProbe.expected(a.length),CpuProbe.transform(a));assertEquals(7,a[0]);assertEquals(196612,a[65535]);}
 @Test public void zeroLength(){assertEquals(0,CpuProbe.transform(new int[0]));}
}
