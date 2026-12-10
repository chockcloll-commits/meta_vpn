package com.meta.vpn;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Intent;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Notification Disconnect action (2026-12-10): the ongoing VPN
 * notification carries a «قطع اتصال» action so the user can cut the
 * connection from the shade without opening the app.
 *
 * <p>The action is an immutable PendingIntent at
 * {@link MetaVpnService#ACTION_STOP} — the same full teardown the
 * power button runs — and the notification body still opens
 * MainActivity. The action rides every foreground notification
 * (connecting/connected/error); when the service stops, the
 * notification (and the action with it) is gone, so there is never a
 * Disconnect action while disconnected.</p>
 *
 * <p>Runs under Robolectric: the service is built (not started) and
 * {@code buildNotification} is called directly — no live tunnel.</p>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class NotificationDisconnectTest {

    private MetaVpnService service() {
        return Robolectric.buildService(MetaVpnService.class).create().get();
    }

    @Test
    public void notificationHasDisconnectAction() {
        MetaVpnService svc = service();
        Notification n = svc.buildNotification("Connected");
        assertNotNull(n.actions);
        assertEquals(1, n.actions.length);
        assertEquals("قطع اتصال", n.actions[0].title.toString());
    }

    @Test
    public void disconnectActionTargetsServiceStop() {
        MetaVpnService svc = service();
        Notification n = svc.buildNotification("Connected");
        PendingIntent action = n.actions[0].actionIntent;
        assertNotNull(action);
        Intent saved = Shadows.shadowOf(action).getSavedIntent();
        assertNotNull(saved);
        assertEquals(MetaVpnService.ACTION_STOP, saved.getAction());
        assertEquals(MetaVpnService.class.getName(), saved.getComponent().getClassName());
    }

    @Test
    public void disconnectActionPresentWhileConnectingToo() {
        MetaVpnService svc = service();
        Notification n = svc.buildNotification("Connecting…");
        assertNotNull(n.actions);
        assertEquals(1, n.actions.length);
        assertEquals("قطع اتصال", n.actions[0].title.toString());
        assertTrue(n.flags + "", (n.flags & Notification.FLAG_ONGOING_EVENT) != 0);
    }

    @Test
    public void notificationBodyStillOpensMainActivity() {
        MetaVpnService svc = service();
        Notification n = svc.buildNotification("Connected");
        assertNotNull(n.contentIntent);
        Intent saved = Shadows.shadowOf(n.contentIntent).getSavedIntent();
        assertNotNull(saved);
        assertEquals(MainActivity.class.getName(), saved.getComponent().getClassName());
    }

    @Test
    public void disconnectPendingIntentIsServiceStop() {
        PendingIntent pi = MetaVpnService.disconnectPendingIntent(
                androidx.test.core.app.ApplicationProvider.getApplicationContext());
        assertNotNull(pi);
        Intent saved = Shadows.shadowOf(pi).getSavedIntent();
        assertEquals(MetaVpnService.ACTION_STOP, saved.getAction());
        assertEquals(MetaVpnService.class.getName(), saved.getComponent().getClassName());
    }
}
