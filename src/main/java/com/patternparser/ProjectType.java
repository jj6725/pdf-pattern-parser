package com.patternparser;

/** Structural type of a pattern PDF — what the iOS app needs to know first. */
public enum ProjectType {
    /** One large grid split across pages, joined at grid boundaries. */
    MULTI_PAGE_TILED,
    /** The whole grid on a single page (possibly repeated as renditions). */
    SINGLE_PAGE,
    /** Several independent patterns in one document. */
    MULTI_MINI,
    /** The grid exists only as a raster image. */
    IMAGE_EMBEDDED,
    /** No stitch grid found. */
    UNKNOWN
}
