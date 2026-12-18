package com.filmscan.pro;

/** Random-access RGB source used for collecting color statistics. */
public interface RgbSource {
    int getRgb(int x, int y);
}
