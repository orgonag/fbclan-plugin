package com.github.orgonag.fbclan;

import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;

// RuneLite development launcher for ./gradlew run.
public class FinalBossPluginTest
{
    @SuppressWarnings("unchecked") // RuneLite's loadBuiltin takes Class<? extends Plugin> varargs.
    public static void main(String[] args) throws Exception
    {
        ExternalPluginManager.loadBuiltin(FinalBossPlugin.class);
        RuneLite.main(args);
    }
}
