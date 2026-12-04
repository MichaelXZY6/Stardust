package dev.xiao.stardust;

import android.graphics.RuntimeShader;

/**
 * 开发用：不开微信，在手机上直接把模块自己的两段着色器编一遍，看系统收不收。
 *   adb shell CLASSPATH=$(adb shell pm path dev.xiao.stardust | cut -d: -f2) app_process / dev.xiao.stardust.ShaderCheck
 */
public final class ShaderCheck {
    public static void main(String[] args) {
        try {
            String s = Volume.patch(GlassBlobMath.AGSL);
            if (s == null) {
                System.out.println("volume: PATCH FAILED (anchor missing)");
            } else {
                RuntimeShader r = new RuntimeShader(s);
                r.setFloatUniform("bevel", 1f, 0f, 0f, 0f);
                r.setFloatUniform("depth", 0f, 0f, 0f, 0f);
                r.setFloatUniform("contact", 0f, 0f, 1f, 0f);
                r.setFloatUniform("keyLight", 0f, -1f);
                System.out.println("volume: ok");
            }
        } catch (Throwable t) {
            System.out.println("volume: COMPILE FAILED: " + t);
        }
        try {
            new RuntimeShader(Popups.KEY_AGSL).setFloatUniform("key", 0f, 0f, 0f);
            System.out.println("key: ok");
        } catch (Throwable t) {
            System.out.println("key: COMPILE FAILED: " + t);
        }
    }
}
