package dev.xiao.stardust;

/**
 * 引擎用 view.setTag(编号, 值) 在视图上记东西，编号在 原工程里是它自己资源表里的。模块的资源表进不了微信，
 * 这里给两个固定编号：0x7e 开头，微信自己的都是 0x7f，系统的是 0x01，撞不上。
 */
final class R {
    private R() {}

    static final class id {
        static final int glass_cover = 0x7e0a0001;
        static final int glass_springs = 0x7e0a0002;
        /** 模块自己用：这个视图已经上过玻璃了，挂着的是对应的对象。 */
        static final int stardust = 0x7e0a0003;
        /** 这个控件往上的容器已经改成不裁孩子了。 */
        static final int stardust_free = 0x7e0a0004;
        /** 这个输入框已经挂上“字变了”的通知，挂着的是替它管事的那个对象。 */
        static final int stardust_text = 0x7e0a0005;
    }
}
