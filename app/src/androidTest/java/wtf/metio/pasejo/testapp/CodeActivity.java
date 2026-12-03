// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo.testapp;

import android.app.Activity;
import android.os.Bundle;
import android.widget.LinearLayout;

/** The second step of another app's sign-in: a single field for a one-time code. */
public class CodeActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout column = Screens.column(this);
        column.addView(Screens.field(this, "Code", Screens.ONE_TIME_CODE, Screens.NUMBER));
        setContentView(column);
    }
}
