package dev.recko.foldtouchpad.core;

/** 由 Shizuku UserService（shell uid）实现，App 主进程通过它发注入指令。 */
interface ITouchInjector {

    void hoverMove(float x, float y);

    void click(float x, float y);

    void scroll(float x, float y, float delta);

    /** 远端进程 uid，用于判定 UserService 是否真以 shell(2000) 运行 */
    int ping();

    /** 入口解析结果与最近一次错误，形如 "uid=2000 entry=InputManagerGlobal err=无" */
    String status();
}
