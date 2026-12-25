package com.neurofusion.ai.cloud;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
public class FreeModelCapabilitiesTest {
  private String row(String id,String price,String ctx,String cap){
    return "{\"id\":\""+id+"\",\"pricing\":{\"prompt\":\""+price+"\",\"completion\":\"0\"},"
      +"\"architecture\":{\"input_modalities\":[\"text\"],\"output_modalities\":[\"text\"]},"
      +"\"supported_parameters\":[],\"context_length\":"+ctx+",\"top_provider\":{\"max_completion_tokens\":"+cap+"}}";
  }
  private List<FreeModelCapabilities> parsed(String... rows)throws Exception{
    String json="{\"data\":["+String.join(",",rows)+"]}";
    return FreeModelCapabilities.fromVerifiedCatalog(json,OpenRouterClient.parseCatalog(json));
  }
  @Test public void metadataOnlyForExistingStrictGate()throws Exception{
    List<FreeModelCapabilities> list=parsed(row("a/ok:free","0","8192","1000"),
      row("b/paid:free","0.1","99999","9999"),row("x/no-suffix","0","8192","1000"));
    assertEquals(1,list.size());assertEquals("a/ok:free",list.get(0).id);
    assertEquals(8192,list.get(0).contextTokens);assertEquals(1000,list.get(0).maxCompletionTokens);
  }
  @Test public void unknownCapacityExcludedWhenRequired()throws Exception{
    List<FreeModelCapabilities> list=parsed(row("a/ok:free","0","8192","1000"),row("z/unknown:free","0","null","null"));
    assertEquals(2,FreeModelCapabilities.rank(list,0,0,null).size());
    assertEquals(1,FreeModelCapabilities.rank(list,2048,512,null).size());
    assertTrue(FreeModelCapabilities.rank(list,8192,1001,null).isEmpty());
  }
  @Test public void measuredRankingCannotAddModels()throws Exception{
    List<FreeModelCapabilities> list=parsed(row("a/alpha:free","0","8192","1000"),row("z/zeta:free","0","8192","1000"));
    Map<String,Double> q=new HashMap<>();q.put("z/zeta:free",0.9);q.put("a/alpha:free",0.6);q.put("b/paid",1.0);
    assertEquals("z/zeta:free",FreeModelCapabilities.rank(list,1,1,q).get(0).id);
    assertEquals("a/alpha:free",FreeModelCapabilities.rank(list,1,1,null).get(0).id);
  }
  @Test public void duplicateModelAndUnknownPriceNotExposed()throws Exception{
    assertTrue(parsed(row("a/ok:free","0","1000","100"),row("a/ok:free","0","1000","100"),
      row("b/unknown:free","?","1000","100")).isEmpty());
  }
}
