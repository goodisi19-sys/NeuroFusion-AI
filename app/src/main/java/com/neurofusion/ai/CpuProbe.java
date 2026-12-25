package com.neurofusion.ai;
final class CpuProbe {
 static long expected(int n) { return 3L*n*(n-1)/2 + 7L*n; }
 static long transform(int[] data) { long sum=0; for(int i=0;i<data.length;i++){data[i]=3*i+7;sum+=data[i];}return sum; }
}
