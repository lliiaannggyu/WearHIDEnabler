package com.teng.wearhid;

import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.os.ParcelUuid;

import java.util.Locale;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * LSPosed module scoped to the Wear OS Settings app.
 *
 * Samsung's Wear OS Bluetooth page hard-codes two gates:
 *  1. StBluetooth*Fragment.isDeviceSupported() only accepts AUDIO_VIDEO (major class 1024).
 *  2. The HID branch is guarded by BluetoothAdapter.semGetB2bHidSupport(), which is a stub
 *     that always returns false on this firmware.
 *
 * The Bluetooth stack itself has the HID Host profile enabled, so making those two gates
 * return true lets the stock page list and pair a Bluetooth mouse / keyboard as usual.
 */
public class Enabler implements IXposedHookLoadPackage {
    private static final String TAG = "WearHidEnabler";
    private static final String TARGET_PKG = "com.google.android.apps.wearable.settings";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) throws Throwable {
        if (!TARGET_PKG.equals(lp.packageName)) {
            return;
        }
        XposedBridge.log(TAG + ": loaded in " + lp.packageName + " (" + lp.processName + ")");

        // Gate 2: make the "B2B HID" flag claim support, enabling the HID branches in the fragments.
        try {
            XposedHelpers.findAndHookMethod(
                    "android.bluetooth.BluetoothAdapter",
                    lp.classLoader,
                    "semGetB2bHidSupport",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            param.setResult(Boolean.TRUE);
                        }
                    });
            XposedBridge.log(TAG + ": hooked BluetoothAdapter.semGetB2bHidSupport -> true");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook semGetB2bHidSupport failed: " + t);
        }

        // Gate 1: allow HID/peripheral devices (major class 1280) and HID UUID devices
        // through isDeviceSupported() in both the main page and the scan page.
        String[] fragments = {
                "com.samsung.android.clockwork.settings.connection.bluetooth.StBluetoothMainFragment",
                "com.samsung.android.clockwork.settings.connection.bluetooth.StBluetoothScanFragment"
        };
        for (String fragment : fragments) {
            try {
                XposedHelpers.findAndHookMethod(
                        fragment,
                        lp.classLoader,
                        "isDeviceSupported",
                        BluetoothDevice.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (Boolean.TRUE.equals(param.getResult())) {
                                    return;
                                }
                                if (param.args.length > 0 && param.args[0] instanceof BluetoothDevice) {
                                    BluetoothDevice device = (BluetoothDevice) param.args[0];
                                    if (isHidLike(device)) {
                                        param.setResult(Boolean.TRUE);
                                        XposedBridge.log(TAG + ": allowed HID device " + safeName(device));
                                    }
                                }
                            }
                        });
                XposedBridge.log(TAG + ": hooked isDeviceSupported in " + fragment);
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": hook isDeviceSupported failed in " + fragment + ": " + t);
            }
        }
    }

    private static boolean isHidLike(BluetoothDevice device) {
        if (device == null) {
            return false;
        }
        try {
            BluetoothClass btClass = device.getBluetoothClass();
            if (btClass != null && btClass.getMajorDeviceClass() == BluetoothClass.Device.Major.PERIPHERAL) {
                return true; // mouse, keyboard, joystick, ...
            }
        } catch (Throwable ignored) {
        }
        try {
            ParcelUuid[] uuids = device.getUuids();
            if (uuids != null) {
                for (ParcelUuid uuid : uuids) {
                    if (uuid == null) {
                        continue;
                    }
                    String s = uuid.toString().toLowerCase(Locale.ROOT);
                    // 00001124 = HID (classic), 00001812 = HID over GATT (BLE)
                    if (s.startsWith("00001124-") || s.startsWith("00001812-")) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String safeName(BluetoothDevice device) {
        try {
            String name = device.getAlias();
            if (name == null) {
                name = device.getName();
            }
            return name == null ? "<unnamed>" : name;
        } catch (Throwable t) {
            return "<unknown>";
        }
    }
}
