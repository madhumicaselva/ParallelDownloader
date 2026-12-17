package com.miniidm.model;

public enum SegmentState {
    PENDING("Pending"),
    DOWNLOADING("Active"),
    PAUSED("Paused"),
    COMPLETED("Done"),
    ERROR("Error");

    private final String label;

    SegmentState(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
