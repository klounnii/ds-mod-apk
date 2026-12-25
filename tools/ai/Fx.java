import com.dcr.core.DcrVoiceFx;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Paths;

/** Fx in48k.wav префикс — прогнать речь через «живые» войсмоды порциями по 10 мс, как в звонке. */
public class Fx {
    public static void main(String[] a) throws Exception {
        byte[] w = Files.readAllBytes(Paths.get(a[0]));
        int n = (w.length - 44) / 2;
        ByteBuffer in = ByteBuffer.wrap(w, 44, n * 2).slice().order(ByteOrder.LITTLE_ENDIAN);
        float[] x = new float[n];
        for (int i = 0; i < n; i++) x[i] = in.getShort(i * 2) / 32768f;
        // Fx in out sweep — женские голоса с разной высотой и тембром
        boolean sweep = a.length > 2;
        int[] list = sweep ? new int[]{DcrVoiceFx.PRESET_FEMALE, DcrVoiceFx.PRESET_GIRL, DcrVoiceFx.PRESET_LADY} : DcrVoiceFx.ORDER;
        for (int p : list) for (int v = 0; v < (sweep ? 9 : 1); v++) {
            if (p == DcrVoiceFx.PRESET_OFF) continue;
            float tone = v / 3 * 2 - 2, timbre = 0.95f + v % 3 * 0.08f;
            if (sweep) DcrVoiceFx.setFemaleTuning(tone, timbre);
            String tag = String.format("%02d", p) + (sweep ? String.format(java.util.Locale.US, "_%+.0f_%.2f", tone, timbre) : "");
            DcrVoiceFx fx = new DcrVoiceFx();
            ByteBuffer o = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN);
            o.put(w, 0, 44);
            float[] b = new float[480];
            long t = System.nanoTime();
            for (int i = 0; i + 480 <= n; i += 480) {
                System.arraycopy(x, i, b, 0, 480);
                fx.configure(p, 48000);
                fx.processInterleaved(b, 480, 1, true, null, 0, false, 0.85f);
                for (float y : b) o.putShort((short) (Math.max(-1, Math.min(1, y)) * 32767));
            }
            System.out.printf("%2d load %.1f%%%n", p, (System.nanoTime() - t) / 1e7 / (n / 48000.0));
            Files.write(Paths.get(a[1] + tag + ".wav"), o.array());
        }
    }
}
