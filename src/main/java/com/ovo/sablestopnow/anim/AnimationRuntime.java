package com.ovo.sablestopnow.anim;

/**
 * 一个动画的**运行期状态**（0–1 进度 + 过渡/脉冲状态机）。
 *
 * <p>刻意不依赖 Minecraft：服务端每 tick 调 {@link #tick(long, int)}，
 * 离线 probe 也能用任意 tick 号验证（见 {@code AnimationProbe}）。
 * 时间单位是 **tick（20 TPS）**；动画记录里的秒在 {@link Animation#durationTicks(double)} 换算。
 *
 * <h2>脉冲</h2>
 * 上升沿 → 1→2（{@code time12}）→ 紧接着 2→1（{@code time21}）→ 停在 0。
 * 执行期间忽略新信号。
 * <h2>切换</h2>
 * 上升沿 → 目标取反；中途再来信号从当前 t 反向，剩余时长按 {@code |target−t|} 折算。
 * <h2>模拟</h2>
 * 直接定位（0–15 信号 → 0–1；手动拖动直接写 t），不经过时间曲线。
 */
public final class AnimationRuntime {

    public enum Phase {
        IDLE,
        /** 正在 0→1（或朝更大的 t 走）。 */
        TO_2,
        /** 正在 1→0（或朝更小的 t 走）。 */
        TO_1,
    }

    private final Animation anim;
    private double t;
    private Phase phase = Phase.IDLE;
    private long startTick;
    private long endTick;
    private double fromT;
    private double toT;
    private int lastSignal;

    // CC 任意模式：独立的姿态过渡，不复用 t 状态机
    private AnimationPose ccFrom = AnimationPose.ZERO;
    private AnimationPose ccTo = AnimationPose.ZERO;
    private AnimationPose ccPose = AnimationPose.ZERO;
    private AnimationEasing ccEasing = AnimationEasing.LINEAR;
    private long ccStartTick;
    private long ccEndTick;
    private boolean ccMoving;

    public AnimationRuntime(final Animation anim) {
        this.anim = anim;
        this.t = anim.savedT();
        this.fromT = this.t;
        this.toT = this.t;
    }

    /** 改参数时保留当前进度（避免编辑一下动画就跳回状态1）。 */
    public AnimationRuntime(final Animation anim, final double initialT) {
        this.anim = anim;
        this.t = AnimationMath.clamp01(initialT);
        this.fromT = this.t;
        this.toT = this.t;
    }

    /** 改参数时同时保留 CC 姿态。 */
    public AnimationRuntime(final Animation anim, final double initialT,
                            final AnimationPose initialPose) {
        this(anim, initialT);
        if (initialPose != null) {
            this.ccPose = initialPose;
            this.ccFrom = initialPose;
            this.ccTo = initialPose;
        }
    }

    public Animation animation() {
        return this.anim;
    }

    public double t() {
        return this.t;
    }

    public Phase phase() {
        return this.phase;
    }

    public boolean running() {
        return this.phase != Phase.IDLE || this.ccMoving;
    }

    /** CC 任意模式的当前姿态。 */
    public AnimationPose pose() {
        return this.ccPose;
    }

    public boolean poseMoving() {
        return this.ccMoving;
    }

    public AnimationEasing easing() {
        return this.ccEasing;
    }

    public double fromT() {
        return this.fromT;
    }

    public double toT() {
        return this.toT;
    }

    public long startTick() {
        return this.startTick;
    }

    public long endTick() {
        return this.endTick;
    }

    /** 存档/重载时用：直接回到记录里的 t。 */
    public void resetFromSaved() {
        this.t = this.anim.savedT();
        this.phase = Phase.IDLE;
        this.fromT = this.t;
        this.toT = this.t;
        this.lastSignal = 0;
        this.ccPose = AnimationPose.ZERO;
        this.ccFrom = AnimationPose.ZERO;
        this.ccTo = AnimationPose.ZERO;
        this.ccMoving = false;
    }

    // ================================================================
    // 每 tick
    // ================================================================

    /**
     * 推进一 tick。
     *
     * @param now    当前游戏 tick（{@code level.getGameTime()}）
     * @param signal 红石强度 0–15（动画是手动输入时忽略）
     */
    public void tick(final long now, final int signal) {
        if (!this.anim.valid()) {
            this.phase = Phase.IDLE;
            this.ccMoving = false;
            return;
        }
        if (this.anim.mode() == AnimationMode.CC) {
            advancePose(now);
            return;
        }
        if (this.anim.input() == AnimationInput.LINK) {
            applyLink(now, signal);
        }
        advance(now);
    }

    private void applyLink(final long now, final int signal) {
        final int clamped = Math.max(0, Math.min(15, signal));
        switch (this.anim.mode()) {
            case ANALOG -> {
                // 红石模拟：单次信号变化按曲线插值到目标；手动拖动则直接写 t。
                final double target = clamped / 15.0;
                if (clamped != this.lastSignal
                        && Math.abs(target - this.t) > 1.0e-9) {
                    startLinkAnalog(now, target);
                }
            }
            case PULSE -> {
                if (clamped > 0 && this.lastSignal == 0) {
                    startPulse(now);
                }
            }
            case TOGGLE -> {
                // 红石切换是**电平语义**：0 → 状态1，1–15 → 状态2。
                // 不能按上升沿 toggle，否则信号反复变化会在两态之间来回跳。
                setLinkLevel(now, clamped > 0 ? 1.0 : 0.0);
            }
            case CC -> {
                // CC 任意模式只接受 CC setPose，红石不参与。
            }
        }
        this.lastSignal = clamped;
    }

    private void advance(final long now) {
        if (this.phase == Phase.IDLE) {
            return;
        }
        final long span = this.endTick - this.startTick;
        double u = span <= 0L ? 1.0 : (now - this.startTick) / (double) span;
        u = AnimationMath.clamp01(u);
        final double eased = this.anim.eased(u);
        this.t = this.fromT + (this.toT - this.fromT) * eased;
        if (u >= 1.0) {
            this.t = this.toT;
            if (this.anim.mode() == AnimationMode.PULSE && this.phase == Phase.TO_2) {
                startReturn(now);
            } else {
                this.phase = Phase.IDLE;
            }
        }
    }

    // ================================================================
    // 手动输入
    // ================================================================

    /** 右键：脉冲。执行中忽略。 */
    public void manualPulse(final long now) {
        if (this.anim.mode() != AnimationMode.PULSE) {
            return;
        }
        startPulse(now);
    }

    /** 右键：切换。 */
    public void manualToggle(final long now) {
        if (this.anim.mode() != AnimationMode.TOGGLE) {
            return;
        }
        toggle(now);
    }

    /** 模拟拖动/红石 0–15：直接写 t。 */
    public void manualAnalog(final double value) {
        if (this.anim.mode() != AnimationMode.ANALOG) {
            return;
        }
        this.t = AnimationMath.clamp01(value);
        this.phase = Phase.IDLE;
    }

    // ================================================================

    private void startPulse(final long now) {
        if (this.phase != Phase.IDLE) {
            return;
        }
        final long ticks = this.anim.ticks12();
        this.fromT = this.t;
        this.toT = 1.0;
        this.phase = Phase.TO_2;
        this.startTick = now;
        this.endTick = now + ticks;
        if (ticks <= 0L) {
            this.t = 1.0;
            startReturn(now);
        }
    }

    private void startReturn(final long now) {
        final long ticks = this.anim.ticks21();
        if (ticks <= 0L || this.t <= 0.0) {
            this.t = 0.0;
            this.phase = Phase.IDLE;
            return;
        }
        this.fromT = this.t;
        this.toT = 0.0;
        this.phase = Phase.TO_1;
        this.startTick = now;
        this.endTick = now + ticks;
    }

    /** 红石模拟的单次变化：从当前 t 按曲线走到目标，时长按变化量折算。 */
    private void startLinkAnalog(final long now, final double target) {
        final double seconds = target > this.t ? this.anim.time12() : this.anim.time21();
        final long ticks = Animation.durationTicks(seconds * Math.abs(target - this.t));
        this.fromT = this.t;
        this.toT = target;
        this.phase = target > this.t ? Phase.TO_2 : Phase.TO_1;
        this.startTick = now;
        this.endTick = now + ticks;
        if (ticks <= 0L) {
            this.t = target;
            this.phase = Phase.IDLE;
        }
    }

    /** 红石切换的电平目标：0=状态1，1=状态2；已经在目标/路上就不重启动画。 */
    private void setLinkLevel(final long now, final double target) {
        if (this.phase == Phase.IDLE) {
            if (Math.abs(this.t - target) < 1.0e-6) {
                return;
            }
        } else if (Math.abs(this.toT - target) < 1.0e-6) {
            return;
        }
        final double seconds = target > this.t ? this.anim.time12() : this.anim.time21();
        final long ticks = Animation.durationTicks(seconds * Math.abs(target - this.t));
        this.fromT = this.t;
        this.toT = target;
        this.phase = target > this.t ? Phase.TO_2 : Phase.TO_1;
        this.startTick = now;
        this.endTick = now + ticks;
        if (ticks <= 0L) {
            this.t = target;
            this.phase = Phase.IDLE;
        }
    }

    private void toggle(final long now) {
        // 目标：过渡中取"当前目标"的反面；静止时取当前 t 的反面
        final double currentTarget = this.phase == Phase.IDLE ? this.t : this.toT;
        final double target = currentTarget >= 0.5 ? 0.0 : 1.0;
        final double seconds = target > this.t ? this.anim.time12() : this.anim.time21();
        final long ticks = Animation.durationTicks(seconds * Math.abs(target - this.t));
        this.fromT = this.t;
        this.toT = target;
        this.phase = target > this.t ? Phase.TO_2 : Phase.TO_1;
        this.startTick = now;
        this.endTick = now + ticks;
        if (ticks <= 0L) {
            this.t = target;
            this.phase = Phase.IDLE;
        }
    }

    // ================================================================

    /**
     * CC 任意模式：从当前姿态平滑到目标姿态。
     *
     * @param target   目标旋转/位置（状态2 同语义）
     * @param seconds  单步时长（秒，20 TPS；0 = 立即）
     * @param easing   缓动方式，null = 线性
     * @param now      当前游戏 tick
     */
    public void manualCcPose(final AnimationPose target, final double seconds,
                             final AnimationEasing easing, final long now) {
        if (this.anim.mode() != AnimationMode.CC || target == null) {
            return;
        }
        final double safeSeconds = Double.isFinite(seconds)
                ? Math.max(0.0, Math.min(3600.0, seconds)) : 0.0;
        final long ticks = Animation.durationTicks(safeSeconds);
        this.ccFrom = this.ccPose;
        this.ccTo = target;
        this.ccEasing = easing == null ? AnimationEasing.LINEAR : easing;
        this.ccStartTick = now;
        this.ccEndTick = now + ticks;
        this.ccMoving = ticks > 0L;
        if (!this.ccMoving) {
            this.ccPose = target;
        }
    }

    private void advancePose(final long now) {
        if (!this.ccMoving) {
            return;
        }
        final long span = this.ccEndTick - this.ccStartTick;
        double u = span <= 0L ? 1.0 : (now - this.ccStartTick) / (double) span;
        u = AnimationMath.clamp01(u);
        this.ccPose = AnimationPose.lerp(this.ccFrom, this.ccTo,
                this.ccEasing.apply(u));
        if (u >= 1.0) {
            this.ccPose = this.ccTo;
            this.ccMoving = false;
        }
    }

    /** 红石输出强度（0–15）。 */
    public int output() {
        return switch (this.anim.mode()) {
            case PULSE -> this.phase == Phase.TO_2 ? 15 : 0;
            case TOGGLE -> this.t >= 0.999 ? 15 : 0;
            case ANALOG -> (int) Math.round(this.t * 15.0);
            case CC -> 0;
        };
    }

    /** 存档用的 t：脉冲/CC 回到 0；切换/模拟保留当前位置。 */
    public double savedT() {
        return this.anim.mode() == AnimationMode.PULSE
                || this.anim.mode() == AnimationMode.CC ? 0.0 : this.t;
    }

    /** 诊断：一行状态。 */
    public String describe() {
        final AnimationPose p = this.ccPose;
        return String.format(java.util.Locale.ROOT,
                "t=%.3f phase=%s pose=(%.3f,%.3f,%.3f / %.3f,%.3f,%.3f) "
                        + "moving=%s out=%d valid=%s mode=%s input=%s",
                this.t, this.phase, p.rx(), p.ry(), p.rz(), p.tx(), p.ty(), p.tz(),
                this.ccMoving, output(), this.anim.valid(),
                this.anim.mode().id(), this.anim.input().id());
    }
}
