package dev.recko.foldtouchpad.core;

interface ITouchInjector {
    void hoverMove(float x, float y);
    void click(float x, float y);
    void scroll(float x, float y, float delta);
    int ping();
}
