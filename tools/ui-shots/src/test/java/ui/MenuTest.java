package ui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

/** Меню обязано открываться всегда: что бы ни было сохранено в «Активности» и как бы его ни закрыли. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w393dp-h852dp-night-xxhdpi")
public class MenuTest {
    private ActivityController<Activity> ctl;
    private Activity a;

    private static Object call(String cls, String name, Class<?>[] t, Object... args) throws Exception {
        Method m = Class.forName("com.dcr.hook." + cls).getDeclaredMethod(name, t);
        m.setAccessible(true);
        return m.invoke(null, args);
    }

    private static Dialog menu() throws Exception {
        Field f = Class.forName("com.dcr.hook.DcrSheet").getDeclaredField("openMain");
        f.setAccessible(true);
        return (Dialog) f.get(null);
    }

    private static void idle(long ms) { ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS); }

    private static void open(Activity a) throws Exception {
        call("DcrSheet", "show", new Class<?>[]{Activity.class}, a);
        idle(1000);
    }

    @Before
    public void start() throws Exception {
        ctl = Robolectric.buildActivity(Activity.class).setup();
        a = ctl.get();
        call("DcrPrefs", "init", new Class<?>[]{Context.class}, a.getApplicationContext());
    }

    @After
    public void stop() throws Exception {
        if (menu() != null) menu().dismiss();
        Field f = Class.forName("com.dcr.hook.DcrSheet").getDeclaredField("shownFrames");
        f.setAccessible(true);
        ((java.util.List<?>) f.get(null)).clear();
    }

    @Test
    public void opensAgainAfterDiscordScreenWasClosed() throws Exception {
        open(a);
        Dialog old = menu();
        assertTrue(old.isShowing());
        ctl.pause().stop().destroy();                   // Discord закрыт жестом «назад», процесс жив
        Activity b = Robolectric.buildActivity(Activity.class).setup().get();
        open(b);
        assertNotSame(old, menu());
        assertTrue(menu().isShowing());
    }

    @Test
    public void touchWhileClosingDoesNotLeaveInvisibleSheet() throws Exception {
        open(a);
        Dialog d = menu();
        View sheet = d.getWindow().getDecorView().findViewWithTag("dcr_sheet");
        View grab = ((android.view.ViewGroup) sheet).getChildAt(0);
        d.onBackPressed();
        idle(120);
        long t = SystemClock.uptimeMillis();
        grab.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 100, 10, 0));
        idle(1500);
        assertFalse(d.isShowing());
        open(a);
        assertNotNull(menu());
        assertTrue(menu().isShowing());
    }

    @Test
    public void badSavedPictureNeverBlocksTheMenu() throws Exception {
        String[] bad = {"https://нет.такого.сайта/x.png", "https://", "http", "чепуха", "file:///etc/hosts", "https://a.b/" + "x".repeat(3000), "mp:external/none"};
        for (String link : bad) {
            Object r = call("DcrActivity", "apply", new Class<?>[]{int.class, String.class, String.class, String.class, String.class,
                    boolean.class, String.class, String.class}, 0, "Игра", "а", "", "", true, link, "");
            assertNotNull(r);
            call("DcrScreens", "showActivity", new Class<?>[]{Activity.class}, a);
            idle(2000);
            assertNotNull(call("DcrActivity", "wire", new Class<?>[0]));
            Dialog before = menu();
            open(a);
            assertNotSame(before, menu());
            assertTrue(link, menu().isShowing());
        }
    }
}
