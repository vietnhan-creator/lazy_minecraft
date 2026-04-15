import baritone.api.Settings;
import java.lang.reflect.*;
public class ReflectBaritoneSettings {
  public static void main(String[] args) {
    for (Field f : Settings.class.getFields()) {
      System.out.println(f.getName() + " :: " + f.getType().getName());
    }
  }
}
