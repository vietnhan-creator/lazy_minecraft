import baritone.api.Settings;
import java.lang.reflect.*;
import java.util.*;
public class ReflectBaritoneSettingValues {
  public static void main(String[] args) throws Exception {
    Constructor<Settings> ctor = Settings.class.getDeclaredConstructor();
    ctor.setAccessible(true);
    Settings s = ctor.newInstance();
    List<String> names = Arrays.asList(
      "freeLook","blockFreeLook","smoothLook","smoothLookTicks",
      "remainWithExistingLookDirection","antiCheatCompatibility",
      "walkWhileBreaking","legitMine","legitMineYLevel","legitMineIncludeDiagonals",
      "randomLooking","randomLooking113","allowSprint"
    );
    Field valueField = Class.forName("baritone.api.Settings$Setting").getField("value");
    for (String name : names) {
      Field f = Settings.class.getField(name);
      Object setting = f.get(s);
      Object value = valueField.get(setting);
      System.out.println(name + " = " + value + " (" + (value == null ? "null" : value.getClass().getName()) + ")");
    }
  }
}
