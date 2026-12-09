package com.meta.vpn;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        // App-local plugin that paints the status/navigation bars per theme.
        registerPlugin(SystemBarsPlugin.class);
        // Native VPN tunnel bridge (Xray-core via the xray-mobile wrapper).
        registerPlugin(MetaVpnPlugin.class);
        super.onCreate(savedInstanceState);
    }
}
