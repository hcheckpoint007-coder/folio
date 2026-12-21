package studio.folio.tablet;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

/** Gives or takes back the test folder, as Android's picker does. It runs in the test package, which owns the folder. */
public class TestFolderGrant extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        Uri tree = Uri.parse(intent.getStringExtra("tree"));
        int use = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        if (intent.getBooleanExtra("give", false)) context.grantUriPermission(intent.getStringExtra("to"), tree,
            use | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        else context.revokeUriPermission(tree, use);
        setResultCode(1);
    }
}
