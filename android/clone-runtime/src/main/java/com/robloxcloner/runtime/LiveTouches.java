package com.robloxcloner.runtime;

import android.app.Activity;
import android.graphics.Point;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

import java.util.LinkedHashMap;

/** Translate normalized dashboard input into a gesture for the current local window. */
final class LiveTouches {
    private static final class Contact {
        final MotionEvent.PointerProperties properties = new MotionEvent.PointerProperties();
        final MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
        Contact(int id) {
            properties.id = id;
            properties.toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords.pressure = 1f;
            coords.size = 1f;
        }
    }

    private final LinkedHashMap<Integer, Contact> contacts = new LinkedHashMap<>();
    private final int[] offset = new int[2];
    private final Point size = new Point();
    private long downTime;

    void dispatch(Activity activity, Bundle data) {
        String action = data.getString("action", "");
        if ("cancel".equals(action)) {
            cancel(activity);
            return;
        }
        int pointer = data.getInt("pointer", -1);
        float x = data.getFloat("x", Float.NaN);
        float y = data.getFloat("y", Float.NaN);
        if (pointer < 0 || !Float.isFinite(x) || !Float.isFinite(y)) return;
        View decor = activity.getWindow().peekDecorView();
        if (decor == null || !decor.isAttachedToWindow()) {
            cancel(activity);
            return;
        }

        Contact touch = contacts.get(pointer);
        int type;
        if ("down".equals(action)) {
            if (touch != null || contacts.size() >= 10) return;
            if (contacts.isEmpty()) downTime = SystemClock.uptimeMillis();
            int used = 0;
            for (Contact existing : contacts.values()) used |= 1 << existing.properties.id;
            touch = new Contact(Integer.numberOfTrailingZeros(~used));
            contacts.put(pointer, touch);
            type = contacts.size() == 1 ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_POINTER_DOWN;
        } else if (touch == null) {
            return;
        } else if ("move".equals(action)) {
            type = MotionEvent.ACTION_MOVE;
        } else if ("up".equals(action)) {
            type = contacts.size() == 1 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_POINTER_UP;
            touch.coords.pressure = 0f;
        } else {
            return;
        }
        activity.getWindowManager().getDefaultDisplay().getRealSize(size);
        decor.getLocationOnScreen(offset);
        touch.coords.x = Math.max(0, Math.min(size.x - 1f, x * size.x)) - offset[0];
        touch.coords.y = Math.max(0, Math.min(size.y - 1f, y * size.y)) - offset[1];
        deliver(activity, type, touch);
        if ("up".equals(action)) contacts.remove(pointer);
    }

    void cancel(Activity activity) {
        if (activity != null && !activity.isDestroyed() && !contacts.isEmpty()) {
            deliver(activity, MotionEvent.ACTION_CANCEL, null);
        }
        contacts.clear();
    }

    private void deliver(Activity activity, int action, Contact changed) {
        int count = contacts.size();
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
        int i = 0;
        for (Contact existing : contacts.values()) {
            if (changed == existing && (action == MotionEvent.ACTION_POINTER_UP ||
                    action == MotionEvent.ACTION_POINTER_DOWN)) {
                action |= i << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
            }
            properties[i] = existing.properties;
            coords[i++] = existing.coords;
        }
        MotionEvent event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action,
                count, properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            activity.dispatchTouchEvent(event);
        } catch (RuntimeException e) {
            // A game may replace its window during a gesture.
            contacts.clear();
        } finally {
            event.recycle();
        }
    }
}
