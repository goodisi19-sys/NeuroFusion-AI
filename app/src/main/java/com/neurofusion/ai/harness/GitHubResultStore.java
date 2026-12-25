package com.neurofusion.ai.harness;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Map;

/** Private, bounded display-only results. No result file is referenced by the model or command parser. */
public final class GitHubResultStore {
    private static final int CAP=128*1024;
    private final File dir;
    public GitHubResultStore(File privateDir){if(!privateDir.isDirectory())throw new IllegalArgumentException("Private task directory required");dir=privateDir;}
    private File path(int step){
        if(step<0||step>=AgentPlan.MAX_STEPS)throw new IllegalArgumentException("Invalid step");
        return new File(dir,"public-result-"+step+".txt");
    }
    /** Save before the completion checkpoint. UI displays only results whose step is committed complete. */
    public void save(int step,GitHubPublicClient.Result result)throws IOException {
        if(result.code!=GitHubPublicClient.Code.OK)throw new IOException("Unsuccessful result");
        StringBuilder text=new StringBuilder("Публичные данные GitHub (непроверенный текст)\n");
        text.append("Репозиторий: ").append(result.repository).append('\n');
        if(result.commit!=null)text.append("Коммит: ").append(result.commit).append('\n');
        if(result.path!=null)text.append("Файл: ").append(result.path).append('\n');
        for(Map<String,String> row:result.untrustedRecords){
            text.append("\n-----\n");for(Map.Entry<String,String> entry:row.entrySet())text.append(entry.getKey()).append(": ").append(entry.getValue()).append('\n');
        }
        if(result.untrustedRecords.isEmpty())text.append("\nНет подходящих записей.\n");
        byte[] bytes=text.toString().getBytes(StandardCharsets.UTF_8);if(bytes.length>CAP)throw new IOException("Result too large");
        File target=path(step),tmp=File.createTempFile("public-result-", ".partial",dir);
        try{
            try(FileOutputStream out=new FileOutputStream(tmp)){out.write(bytes);out.getFD().sync();}
            Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{tmp.delete();}
    }
    public String display(int step)throws IOException{
        File f=path(step);if(!f.isFile()||f.length()>CAP)throw new IOException("Result unavailable");
        byte[] b=Files.readAllBytes(f.toPath());if(b.length>CAP)throw new IOException("Result too large");
        return new String(b,StandardCharsets.UTF_8);
    }
}
