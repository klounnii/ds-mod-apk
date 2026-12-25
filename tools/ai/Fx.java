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
        for (int p : DcrVoiceFx.ORDER) {
            if (p == DcrVoiceFx.PRESET_OFF) continue;
            DcrVoiceFx fx = new DcrVoiceFx();
            ByteBuffer o = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN);
            o.put(w, 0, 44);
            float[] b = new float[480];
            long t = System.nanoTime();
            for (int i = 0; i + 480 <= n; i += 480) {
                System.arraycopy(x, i, b, 0, 480);
                fx.configure(p, 48000);
                fx.processInterleaved(b, 480, 1, true, null, 0, false, 0.85f);
                for (float v : b) o.putShort((short) (Math.max(-1, Math.min(1, v)) * 32767));
            }
            System.out.printf("%2d load %.1f%%%n", p, (System.nanoTime() - t) / 1e7 / (n / 48000.0));
            Files.write(Paths.get(a[1] + String.format("%02d", p) + ".wav"), o.array());
        }
    }
}
