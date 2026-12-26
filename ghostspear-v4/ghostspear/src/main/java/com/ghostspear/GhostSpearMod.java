package com.ghostspear;

import net.fabricmc.api.ModInitializer;

public class GhostSpearMod implements ModInitializer {
    public static final String MOD_ID = "ghostspear";

    @Override
    public void onInitialize() {
        GhostSpear.register();
    }
}
