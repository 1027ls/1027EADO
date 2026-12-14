package cn.eado1027.track;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/** Uses the parent's full available screen area without aspect-ratio scaling or letterboxing. */
final class LandscapeStage extends ViewGroup {
    private final View content;
    LandscapeStage(Context context, View content) {
        super(context); this.content = content;
        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }
    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
        setMeasuredDimension(w, h);
        content.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
    }
    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        content.layout(0, 0, r - l, b - t);
    }
}
