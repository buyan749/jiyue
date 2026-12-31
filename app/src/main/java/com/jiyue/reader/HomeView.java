package com.jiyue.reader;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

final class HomeView extends FrameLayout {
    static final class Session {
        boolean discovery;
        DiscoverView.Position position = new DiscoverView.Position();

        String backLabel() { return discovery ? "返回发现" : "返回书架"; }

        void restore(Session previous) {
            discovery = previous.discovery;
            position = previous.position;
        }
    }

    private final Session session;
    private final ShelfView shelf;
    private final DiscoverView discover;
    private final DiscoverOptionsOverlay overlay;
    private final int slop;
    private float startX, startY;
    private boolean tracking, switching;

    HomeView(Context context, ShelfView shelf, ReadingSettings appearance, Session session,
             OnlineResultsView.ReadAction read) {
        super(context);
        this.session = session;
        this.shelf = shelf;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        shelf.setDiscover(() -> show(true));
        overlay = new DiscoverOptionsOverlay(context, appearance);
        discover = new DiscoverView(context, appearance, session.position, () -> show(false), read, overlay);
        addView(shelf, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
        addView(discover, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
        addView(overlay, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
        show(session.discovery);
    }

    private void show(boolean discovery) {
        session.discovery = discovery;
        shelf.setVisibility(discovery ? GONE : VISIBLE);
        discover.setVisibility(discovery ? VISIBLE : GONE);
        if (discovery) discover.open();
        else discover.close();
    }

    void save() {
        if (session.discovery) discover.savePosition();
    }

    void saveForReading() {
        if (session.discovery) discover.saveForReading();
    }

    boolean handleBack() {
        if (!session.discovery) return shelf.handleBack();
        if (overlay.dismiss()) return true;
        show(false);
        return true;
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (overlay.getVisibility() == VISIBLE) {
            tracking = switching = false;
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                startX = event.getX();
                startY = event.getY();
                switching = false;
                tracking = session.discovery ? discover.canChangePage(startY) : shelf.canChangePage(startY);
                break;
            case MotionEvent.ACTION_MOVE:
                if (!tracking) break;
                float dx = event.getX() - startX;
                float dy = event.getY() - startY;
                if (Math.abs(dy) > slop && Math.abs(dy) >= Math.abs(dx)) tracking = false;
                if (Math.abs(dx) > slop * 2 && Math.abs(dx) > Math.abs(dy) * 1.5f
                        && (session.discovery ? dx > 0 : dx < 0)) {
                    switching = true;
                    return true;
                }
                break;
            default:
                tracking = false;
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN && tracking) return true;
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE && tracking && !switching) {
            onInterceptTouchEvent(event);
            return true;
        }
        if (!switching) return super.onTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            float dx = event.getX() - startX;
            if ((session.discovery ? dx : -dx) >= Ui.dp(getContext(), 56)) show(!session.discovery);
            switching = false;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) switching = false;
        return true;
    }
}
