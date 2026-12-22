package de.marcel.zeitwaechter;

import android.content.Context;
import android.graphics.Canvas;
import android.util.AttributeSet;
import android.view.View;

/** Die Eule oben auf „Heute“. Sie sitzt auf der Karte darunter. */
public class EuleView extends View {

    private Eule.Stimmung stimmung = Eule.Stimmung.WARTET;
    private float fortschritt = 0f;

    public EuleView(Context c) {
        this(c, null);
    }

    public EuleView(Context c, AttributeSet attrs) {
        super(c, attrs);
        setContentDescription(stimmung.beschreibung);
    }

    void set(Eule.Stimmung s, float fortschritt) {
        if (s != stimmung) setContentDescription(s.beschreibung);
        this.stimmung = s;
        this.fortschritt = fortschritt;
        invalidate(); // auch ohne neue Stimmung, damit die Zeiger mitlaufen
    }

    @Override
    protected void onDraw(Canvas canvas) {
        Eule.zeichne(getContext(), canvas, getWidth(), getHeight(), stimmung, fortschritt, System.currentTimeMillis());
    }
}
