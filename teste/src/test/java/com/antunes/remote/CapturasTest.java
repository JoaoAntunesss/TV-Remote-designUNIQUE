package com.antunes.remote;
import android.graphics.*;import android.view.View;import java.io.*;
import org.junit.Test;import org.junit.runner.RunWith;import org.robolectric.*;import org.robolectric.annotation.*;import org.robolectric.shadows.ShadowLooper;
@RunWith(RobolectricTestRunner.class) @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class CapturasTest {
  void tira(String n) throws Exception {
    android.content.Context c = RuntimeEnvironment.getApplication();
    c.getSharedPreferences("tv", 0).edit().putString("host","10.255.255.1").putString("name","TV da sala").commit();
    MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().visible().get();
    ShadowLooper.idleMainLooper();
    View v = a.getWindow().getDecorView(); Bitmap b = Bitmap.createBitmap(v.getWidth(), v.getHeight(), Bitmap.Config.ARGB_8888); v.draw(new Canvas(b));
    new File("build/capturas").mkdirs(); try (FileOutputStream o = new FileOutputStream("build/capturas/"+n+".png")) { b.compress(Bitmap.CompressFormat.PNG, 100, o); }
  }
  @Test @Config(sdk=34, qualifiers="pt-rPT-w392dp-h850dp-420dpi") public void normal() throws Exception { tira("normal"); }
  @Test @Config(sdk=34, qualifiers="pt-rPT-w360dp-h640dp-320dpi", fontScale=1.3f) public void pequeno() throws Exception { tira("pequeno"); }
}
