package com.miniidm;

/**
 * Non-Application launcher wrapper so IDE classpath launches work cleanly with JavaFX dependencies.
 */
public final class Launcher {

    private Launcher() {
    }

    public static void main(String[] args) {
        App.main(args);
    }
}
