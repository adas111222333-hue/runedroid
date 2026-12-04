// Copyright 2013 The Chromium Authors
// Use of this source code is governed by a BSD-style license that can be
// found in the LICENSE file.

package com.termux.x11.input;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

/**
 * Helper class for disambiguating whether to treat a two-finger gesture as a swipe or a pinch.
 * Initially, the status will be unknown, until the fingers have moved sufficiently far to
 * determine the intent, and locked in for the rest of the gesture from then on.
 */
@SuppressWarnings("ConstantConditions")
public class SwipeDetector {
    public static final int UNKNOWN = 0, SWIPE = 1, PINCH = 2;

    private int mState = UNKNOWN;

    /** Coordinates of the two pointers at the start of the gesture. */
    private float mFirstX0;
    private float mFirstY0;
    private float mFirstX1;
    private float mFirstY1;

    /**
     * The coordinates above are valid when this flag is set. Used to determine whether a
     * MotionEvent's pointer coordinates are the first ones of the gesture.
     */
    private boolean mInGesture;

    /**
     * Threshold squared-distance, in pixels, to use for motion-detection.
     */
    private final int mTouchSlopSquare;
    /** Finger travel (squared, px) before rotate-or-zoom is decided. */
    private final float mDecideSquare;

    private void reset() {
        mState = UNKNOWN;
        mInGesture = false;
    }

    /** Construct a new detector, using the context to determine movement thresholds. */
    public SwipeDetector(Context context) {
        ViewConfiguration config = ViewConfiguration.get(context);
        int touchSlop = config.getScaledTouchSlop();
        mTouchSlopSquare = touchSlop * touchSlop;
        float decide = touchSlop * 1.5f; // about 12 dp
        mDecideSquare = decide * decide;
    }

    /** Returns whether a swipe is in progress. */
    public boolean isSwiping() {
        return mState == SWIPE;
    }

    /** Returns whether a pinch is in progress. */
    public boolean isPinching() {
        return mState == PINCH;
    }

    /**
     * Analyzes the touch event to determine whether the user is swiping or pinching. Only
     * motion events with 2 pointers are considered here. Once the gesture is determined to be a
     * swipe or a pinch, further 2-finger motion-events will be ignored. When a different event is
     * passed in (motion event with != 2 pointers, or some other event type), this object will
     * revert back to the original UNKNOWN state.
     */
    public void onTouchEvent(MotionEvent event) {
        if (event.getPointerCount() != 2) {
            reset();
            return;
        }

        // Only MOVE or DOWN events are considered - all other events should finish any current
        // gesture and reset the detector. In addition, a DOWN event should reset the detector,
        // since it signals the start of the gesture. If the events are consistent, a DOWN event
        // will occur at the start of the gesture, but this implementation tries to cope in case
        // the first event is MOVE rather than DOWN.
        int action = event.getActionMasked();
        if (action != MotionEvent.ACTION_MOVE) {
            reset();
            if (action != MotionEvent.ACTION_POINTER_DOWN)
                return;
        }

        // If the gesture is already determined, there is no need for further processing - the
        // state should remain the same until the gesture is complete, as tested above.
        if (mState != UNKNOWN)
            return;

        float currentX0 = event.getX(0);
        float currentY0 = event.getY(0);
        float currentX1 = event.getX(1);
        float currentY1 = event.getY(1);
        if (!mInGesture) {
            // This is the first event of the gesture, so store the pointer coordinates.
            mFirstX0 = currentX0;
            mFirstY0 = currentY0;
            mFirstX1 = currentX1;
            mFirstY1 = currentY1;
            mInGesture = true;
            return;
        }

        // RuneDroid: decide by what the fingers did together, once they've done enough of it to
        // tell: the point between them travelling = SWIPE (camera rotation), the gap between them
        // changing = PINCH (zoom). The old test (both fingers past the touch slop, same direction
        // or not) decided after a millimetre or two, so a rotation with fingers drifting apart
        // could lock in as a zoom (or the other way round), and a pinch with one finger still
        // never decided. Locked for the rest of the gesture, as before.
        float travel = (float) Math.hypot((currentX0 + currentX1 - mFirstX0 - mFirstX1) / 2,
                (currentY0 + currentY1 - mFirstY0 - mFirstY1) / 2);
        float spanChange = Math.abs((float) Math.hypot(currentX1 - currentX0, currentY1 - currentY0)
                - (float) Math.hypot(mFirstX1 - mFirstX0, mFirstY1 - mFirstY0));
        if (travel * travel < mDecideSquare && spanChange * spanChange < mDecideSquare)
            return;
        mState = travel > spanChange ? SWIPE : PINCH;
    }
}
