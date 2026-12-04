package dev.recko.foldtouchpad.core;

/**
 * 由 Shizuku UserService（shell uid 2000）实现，App 主进程通过它发注入指令。
 *
 * P1 起指针生命周期显式化：enter → move* → (down → move* → up)* → exit。
 * 每次调用都是一次 binder 往返，调用方负责合帧（PointerKernel 以 8ms 一拍）。
 */
interface ITouchInjector {

    /** 指针首次进入屏幕（ACTION_HOVER_ENTER），不发这一步部分 App 收不到 hover。 */
    void hoverEnter(float x, float y);

    /** 指针移动但未按下（ACTION_HOVER_MOVE）。 */
    void hoverMove(float x, float y);

    /** 指针离开屏幕/控件（ACTION_HOVER_EXIT）。 */
    void hoverExit(float x, float y);

    /** 主键按下（ACTION_DOWN，buttonState=BUTTON_PRIMARY）。 */
    void pointerDown(float x, float y);

    /** 按住主键移动（ACTION_MOVE），downTime 沿用 pointerDown 那一次。 */
    void pointerMove(float x, float y);

    /** 主键抬起（ACTION_UP，buttonState=0）。 */
    void pointerUp(float x, float y);

    /** 中断当前手势（ACTION_CANCEL），用于触摸被系统抢走时。 */
    void pointerCancel(float x, float y);

    /** 复合单击：hoverEnter → down → up。 */
    void click(float x, float y);

    /** 右键单击：hoverEnter → down(BUTTON_SECONDARY) → up。 */
    void rightClick(float x, float y);

    /** 滚轮（ACTION_SCROLL），delta 为正=向下滚。 */
    void scroll(float x, float y, float delta);

    /** 双轴滚轮：vDelta 垂直、hDelta 水平。 */
    void wheel(float x, float y, float vDelta, float hDelta);

    /** 远端进程 uid，用于判定 UserService 是否真以 shell(2000) 运行 */
    int ping();

    /** 入口解析结果与最近一次错误，形如 "uid=2000 entry=InputManagerGlobal err=无" */
    String status();

    /**
     * 通知栏（NotificationShade）是否展开。App 主进程没有读窗口栈的权限，
     * 只能让 shell 侧跑一次 dumpsys 再回答（实测一次约 30ms，1s 一次可接受）。
     */
    boolean shadeExpanded();

    /**
     * 以 shell uid 执行一条命令并返回输出（最多 64KB）。
     * 用来绕开「后台应用不能拉起前台服务」的限制：
     * `am start-foreground-service` 由 shell 发出时不受该限制。
     */
    String exec(String cmd);

    /** 目标 uid：>0 时用 injectInputEventToTarget 直接投给该 App，绕开自己的覆盖窗 */
    void setTargetUid(int uid);

    /** 当前设备是否支持 injectInputEventToTarget */
    boolean supportsTarget();
}
