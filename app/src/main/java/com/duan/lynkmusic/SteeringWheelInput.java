package com.duan.lynkmusic;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

/**
 * 领克/亿咖通车机的方向盘媒体键不走 Android 标准 MediaSession：
 * SVP 输入设备先把键事件交给系统 com.geely.inputservice（OneOS InputService），
 * InputService 再通过 IInputManager 把自定义键码（200085/200087/200088）
 * 分发给注册了 IInputListener 的进程（媒体中心 KeyInputController 就是这么收的）。
 *
 * 第三方应用可以直接绑定导出的 InputService 并注册监听，不需要系统签名权限。
 * 这里用原始 Binder 事务实现，避免引入 OneOS SDK 依赖。
 */
public final class SteeringWheelInput {
    private static final String TAG = "LynkSteering";
    private static final String INPUT_PACKAGE = "com.geely.inputservice";
    private static final String INPUT_SERVICE = "com.geely.inputservice.InputService";
    private static final String INPUT_ACTION = "android.intent.action.GEELY_INPUT_SERVICE";
    private static final String IINPUT_MANAGER = "com.geely.lib.oneosapi.input.IInputManager";
    private static final String IINPUT_LISTENER = "com.geely.lib.oneosapi.input.IInputListener";

    public static final int KEY_R_MEDIA_PLAY_PAUSE = 200085;
    public static final int KEY_R_MEDIA_NEXT = 200087;
    public static final int KEY_R_MEDIA_PREVIOUS = 200088;

    public interface Callback {
        void onSteeringShortClick(int keyCode);
    }

    private final Context context;
    private final Callback callback;
    private IBinder remote;
    private boolean bound;
    private boolean registered;

    private final IBinder listener = new Binder() {
        @Override public String getInterfaceDescriptor() {
            return IINPUT_LISTENER;
        }

        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code == IBinder.INTERFACE_TRANSACTION) {
                reply.writeString(IINPUT_LISTENER);
                return true;
            }
            switch (code) {
                case 1: // onKeyCodeEvent(keyCode, event, softKeyFunction)
                    data.enforceInterface(IINPUT_LISTENER);
                    data.readInt();
                    data.readInt();
                    data.readInt();
                    reply.writeNoException();
                    return true;
                case 2: // onShortClick(keyCode, softKeyFunction)
                    data.enforceInterface(IINPUT_LISTENER);
                    int keyCode = data.readInt();
                    int softKeyFunction = data.readInt();
                    reply.writeNoException();
                    Log.i(TAG, "shortClick key=" + keyCode + " soft=" + softKeyFunction);
                    callback.onSteeringShortClick(keyCode);
                    return true;
                case 3: // onHoldingPressStarted
                case 4: // onHoldingPressStopped
                case 5: // onLongPressTriggered
                case 6: // onDoubleClick
                    data.enforceInterface(IINPUT_LISTENER);
                    data.readInt();
                    data.readInt();
                    reply.writeNoException();
                    return true;
                default:
                    return super.onTransact(code, data, reply, flags);
            }
        }
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            remote = service;
            registered = registerOnRemote();
            Log.i(TAG, "InputService connected, registered=" + registered);
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            remote = null;
            registered = false;
            Log.w(TAG, "InputService disconnected");
        }
    };

    public SteeringWheelInput(Context context, Callback callback) {
        this.context = context.getApplicationContext();
        this.callback = callback;
    }

    public void bind() {
        if (bound) return;
        try {
            Intent intent = new Intent(INPUT_ACTION);
            intent.setComponent(new ComponentName(INPUT_PACKAGE, INPUT_SERVICE));
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE);
            Log.i(TAG, "bind InputService=" + bound);
        } catch (Throwable t) {
            bound = false;
            Log.w(TAG, "bind InputService failed", t);
        }
    }

    public void unbind() {
        IBinder binder = remote;
        if (registered && binder != null) {
            unregisterOnRemote(binder);
        }
        registered = false;
        remote = null;
        if (bound) {
            try {
                context.unbindService(connection);
            } catch (Throwable ignored) {
            }
            bound = false;
        }
    }

    private boolean registerOnRemote() {
        IBinder binder = remote;
        if (binder == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(IINPUT_MANAGER);
            data.writeStrongBinder(listener);
            data.writeString(context.getPackageName());
            data.writeIntArray(new int[]{
                    KEY_R_MEDIA_PLAY_PAUSE,
                    KEY_R_MEDIA_NEXT,
                    KEY_R_MEDIA_PREVIOUS,
                    85
            });
            boolean ok = binder.transact(3, data, reply, 0);
            if (ok) reply.readException();
            Log.i(TAG, "registerListener ok=" + ok);
            return ok;
        } catch (Throwable t) {
            Log.w(TAG, "registerListener failed", t);
            return false;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private void unregisterOnRemote(IBinder binder) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(IINPUT_MANAGER);
            data.writeStrongBinder(listener);
            data.writeString(context.getPackageName());
            boolean ok = binder.transact(4, data, reply, 0);
            if (ok) reply.readException();
        } catch (Throwable ignored) {
        } finally {
            reply.recycle();
            data.recycle();
        }
    }
}
