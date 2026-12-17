package com.miniidm.model;

public enum DownloadStatus {
    IDLE("Ready"),
    PROBING("Inspecting URL..."),
    DOWNLOADING("Downloading"),
    PAUSED("Paused"),
    COMPLETED("Completed"),
    CANCELLED("Cancelled"),
    ERROR("Error");

    private final String label;

    DownloadStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
