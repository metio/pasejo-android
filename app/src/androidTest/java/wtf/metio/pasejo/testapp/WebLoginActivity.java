// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo.testapp;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.view.ViewStructure;
import android.widget.LinearLayout;

/**
 * A login form that reports a web page to autofill, as a browser does: the
 * form's node passes the intent's {@link #EXTRA_PAGE} to
 * {@link ViewStructure#setWebDomain}, which derives the web scheme and domain
 * from it.
 */
public class WebLoginActivity extends Activity {
    public static final String EXTRA_PAGE = "page";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Page column = new Page(this, getIntent().getStringExtra(EXTRA_PAGE));
        Screens.inset(column);
        column.addView(Screens.field(this, "Username", Screens.USERNAME, Screens.TEXT));
        column.addView(Screens.field(this, "Password", Screens.PASSWORD_HINT, Screens.PASSWORD));
        setContentView(column);
    }

    private static final class Page extends LinearLayout {
        private final String page;

        Page(Context context, String page) {
            super(context);
            this.page = page;
            setOrientation(LinearLayout.VERTICAL);
            // A layout is left out of the autofill structure unless it is
            // important, and its domain with it.
            setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_YES);
        }

        @Override
        public void onProvideAutofillStructure(ViewStructure structure, int flags) {
            super.onProvideAutofillStructure(structure, flags);
            structure.setWebDomain(page);
        }
    }
}
