package com.neurofusion.ai.npu;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.io.*;
import java.util.zip.*;
import static org.junit.Assert.*;
public class NpuArchiveTest {
 @Rule public TemporaryFolder temp=new TemporaryFolder();
 private byte[] zip(String... records)throws Exception {
  ByteArrayOutputStream bytes=new ByteArrayOutputStream();
  try(ZipOutputStream zip=new ZipOutputStream(bytes)){
   for(String item:records){zip.putNextEntry(new ZipEntry(item));zip.write("abc".getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();}
  }return bytes.toByteArray();
 }
 private File extract(long max,String... records)throws Exception{
  return NpuArchive.extract(new ByteArrayInputStream(zip(records)),new File(temp.getRoot(),"out"),max,()->{});
 }
 @Test public void valid()throws Exception{
  File directory=extract(500,"bundle/metadata.json","bundle/context.bin","bundle/tokenizer.json");
  assertTrue(new File(directory,"context.bin").isFile());
 }
 @Test public void traversalRejectedAndCleaned()throws Exception{
  try{extract(500,"../outside.bin");fail();}catch(IOException expected){}
  assertFalse(new File(temp.getRoot(),"outside.bin").exists());
  assertFalse(new File(temp.getRoot(),"out").exists());
 }
 @Test public void executableRejected()throws Exception {
  try{extract(500,"metadata.json","model.bin","libQnnHtp.so");fail();}catch(IOException expected){}
 }
 @Test public void zipInflationBounded()throws Exception {
  try{extract(2,"metadata.json","model.bin");fail();}catch(IOException expected){}
 }
 @Test public void missingMetadataRejected()throws Exception{
  try{extract(500,"model.bin");fail();}catch(IOException expected){}
 }
 @Test public void mixedRootsRejected()throws Exception{
  try{extract(500,"a/metadata.json","b/model.bin");fail();}catch(IOException expected){}
 }
}
