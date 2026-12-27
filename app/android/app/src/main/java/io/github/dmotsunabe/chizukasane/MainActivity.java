package io.github.dmotsunabe.chizukasane;

import android.os.Bundle;
import androidx.activity.EdgeToEdge;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // 衛星の数を流す自前のプラグイン（GnssPlugin）を、土台より先に登録する
        registerPlugin(GnssPlugin.class);
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
    }
}
