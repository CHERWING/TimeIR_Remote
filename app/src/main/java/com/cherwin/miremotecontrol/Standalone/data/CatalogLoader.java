package com.cherwin.miremotecontrol.Standalone.data;

import android.content.Context;

import com.cherwin.miremotecontrol.Standalone.core.DeviceDefinition;
import com.cherwin.miremotecontrol.Standalone.core.RemoteCatalog;
import com.cherwin.miremotecontrol.Standalone.core.RemoteDefinition;
import com.cherwin.miremotecontrol.Standalone.core.RemoteSummary;

/** 按 DeviceStore.Device 从内置目录加载完整 RemoteDefinition。 */
public final class CatalogLoader {
    private CatalogLoader() {}

    public static RemoteDefinition load(Context ctx, DeviceStore.Device dev) throws Exception {
        if (dev == null) throw new IllegalArgumentException("设备为空");
        RemoteCatalog catalog = new RemoteCatalog(ctx.getApplicationContext());
        DeviceDefinition dd = null;
        for (DeviceDefinition d : catalog.loadDevices()) {
            if (d.getDeviceId() == dev.deviceType) { dd = d; break; }
        }
        if (dd == null) throw new IllegalStateException("码库中找不到设备类型 " + dev.deviceType);
        String source = dev.modelId != null && dev.modelId.indexOf('_') > 0
                ? dev.modelId.substring(0, dev.modelId.indexOf('_')).toLowerCase(java.util.Locale.ROOT)
                : "unknown";
        RemoteSummary sum = new RemoteSummary(dev.modelId, source, 0, 0, 0, 0, true, null);
        return catalog.loadRemote(dd, sum);
    }
}
