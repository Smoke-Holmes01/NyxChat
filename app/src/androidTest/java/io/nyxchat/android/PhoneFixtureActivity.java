package io.nyxchat.android;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

// Standalone page in the instrumentation APK only. It neither reads nor writes user data.
public final class PhoneFixtureActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (getIntent().getBooleanExtra("secure", false))
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout column = new LinearLayout(this);
        column.setPadding(0, (int)(64 * getResources().getDisplayMetrics().density), 0, 0);
        column.setOrientation(LinearLayout.VERTICAL);
        TextView label = new TextView(this);
        label.setText("Demo page");
        column.addView(label);
        EditText field = new EditText(this);
        field.setHint("Test field");
        if (getIntent().getBooleanExtra("private", false)) {
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            field.setHint("Password");
        }
        column.addView(field);
        Button button = new Button(this);
        button.setText("Try action");
        button.setOnClickListener(v -> label.setText("Tap worked"));
        button.setOnLongClickListener(v -> { label.setText("Hold worked"); return true; });
        column.addView(button);
        ScrollView view = new ScrollView(this);
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        for (int i = 1; i <= 50; i++) {
            TextView row = new TextView(this);
            row.setText("Example row " + i);
            row.setTextSize(28);
            rows.addView(row);
        }
        view.addView(rows);
        column.addView(view);
        setContentView(column);
    }
}
