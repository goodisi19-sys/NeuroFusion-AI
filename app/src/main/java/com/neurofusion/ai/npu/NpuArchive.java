package com.neurofusion.ai.npu;

import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Extract trusted model data only into a new private directory. No executable files or traversal. */
public final class NpuArchive {
    private static final long GIB=1024L*1024*1024;
    public static final long MAX_BYTES=8*GIB;
    private static final long RESERVE=GIB;
    private static final int MAX_ENTRIES=128;
    private static final Set<String> EXT=new HashSet<>(Arrays.asList("json","bin","txt","model","tiktoken","jinja","md"));
    private NpuArchive(){}
    public static File extract(InputStream source, File root, long maxBytes, Runnable cancel) throws IOException {
        if(maxBytes<=0 || maxBytes>MAX_BYTES || root.exists() || !root.mkdir()) throw new IOException("New private destination required");
        boolean ok=false;
        try(ZipInputStream zip=new ZipInputStream(new BufferedInputStream(source))) {
            final String boundary=root.getCanonicalPath()+File.separator;
            Set<String> names=new HashSet<>();
            File metadata=null; int bins=0,count=0;
            long total=0L;
            byte[] buf=new byte[128*1024];
            ZipEntry entry;
            while((entry=zip.getNextEntry())!=null) {
                cancel.run();
                if(++count>MAX_ENTRIES) throw new IOException("Too many entries");
                String name=entry.getName();
                if(name.isEmpty() || name.length()>240 || name.startsWith("/") || name.contains("\\") || name.contains(":")) throw new IOException("Invalid entry");
                String trimmed=entry.isDirectory() && name.endsWith("/")?name.substring(0,name.length()-1):name;
                for(String part:trimmed.split("/",-1)) if(part.isEmpty() || part.equals(".") || part.equals("..") || part.startsWith(".")) throw new IOException("Invalid path");
                if(!names.add(trimmed)) throw new IOException("Duplicate entry");
                File dest=new File(root,trimmed);
                if(!dest.getCanonicalPath().startsWith(boundary)) throw new IOException("Path escaped root");
                if(entry.isDirectory()) { if(!dest.mkdirs() && !dest.isDirectory()) throw new IOException("Invalid directory"); continue; }
                int dot=dest.getName().lastIndexOf('.');
                if(dot<0 || !EXT.contains(dest.getName().substring(dot+1).toLowerCase(Locale.ROOT))) throw new IOException("Unexpected file type");
                File parent=dest.getParentFile();
                if(!parent.mkdirs() && !parent.isDirectory()) throw new IOException("Invalid parent");
                if(dest.exists()) throw new IOException("Duplicate file");
                long fileTotal=0;
                try(FileOutputStream out=new FileOutputStream(dest)) {
                    int n;
                    while((n=zip.read(buf))!=-1) {
                        cancel.run();
                        if(n==0)continue;
                        if(n>maxBytes-total || root.getUsableSpace()<RESERVE+n) throw new IOException("Size/disk limit");
                        if(!dest.getName().endsWith(".bin") && fileTotal+n>32L*1024*1024) throw new IOException("Metadata too large");
                        out.write(buf,0,n); total+=n;fileTotal+=n;
                    }
                    out.getFD().sync();
                }
                if(dest.getName().equals("metadata.json")) {
                    if(metadata!=null || fileTotal<2) throw new IOException("Missing/duplicate metadata");
                    metadata=dest;
                }
                if(dest.getName().endsWith(".bin") && fileTotal>0) bins++;
                zip.closeEntry();
            }
            if(metadata==null || bins==0) throw new IOException("QAIRT metadata.json and binary shards required");
            File modelDir=metadata.getParentFile();
            for(String name:names) {
                File f=new File(root,name);
                if(f.isFile() && !f.getCanonicalPath().startsWith(modelDir.getCanonicalPath()+File.separator)) throw new IOException("Multiple roots");
            }
            ok=true;return modelDir;
        } finally { if(!ok) remove(root); }
    }
    public static void remove(File root) { File[] files=root.listFiles();if(files!=null)for(File f:files)remove(f); root.delete(); }
}
