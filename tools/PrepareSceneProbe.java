import net.coolhome.companion.SceneDraft;
import org.json.*;
import java.nio.file.*;
import java.util.*;
public final class PrepareSceneProbe {
 public static void main(String[] args)throws Exception {
  JSONObject rule=new JSONObject(new String(Files.readAllBytes(Paths.get(args[0])),"UTF-8")).getJSONObject("data");
  JSONObject tsl=new JSONObject(new String(Files.readAllBytes(Paths.get(args[1])),"UTF-8")).getJSONObject("data");
  JSONObject family=new JSONObject(new String(Files.readAllBytes(Paths.get(args[2])),"UTF-8")).getJSONObject("data").getJSONArray("list").getJSONObject(0);
  JSONObject action=rule.getJSONArray("actions").getJSONObject(0);JSONArray selected=new JSONArray();
  JSONArray properties=action.getJSONArray("property");for(int i=0;i<properties.length();i++)if(properties.getJSONObject(i).getString("code").equals("temp_set")){JSONObject p=properties.getJSONObject(i);p.put("value","19.0");selected.put(p);}
  if(selected.length()!=1)throw new IllegalStateException("No verified target property");action.put("property",selected);rule.put("actions",new JSONArray().put(action));
  Map<String,JSONObject> schemas=new HashMap<>();schemas.put(action.getString("productKey"),tsl);JSONObject draft=SceneDraft.fromAutomation(rule,schemas);
  draft.put("fid",family.getString("fid"));draft.put("isCommon",false);draft.getJSONObject("sceneInfo").put("name","Coolhome validation temporary "+System.currentTimeMillis());
  Path out=Paths.get(args[3]);Files.write(out,draft.toString(2).getBytes("UTF-8"));Files.setPosixFilePermissions(out,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));System.out.println("Prepared manual-only temporary scene draft; no trigger or execution request.");
 }
}
