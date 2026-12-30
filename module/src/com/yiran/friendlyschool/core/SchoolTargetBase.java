package com.yiran.friendlyschool.core;

/** 只有应用入口参与包名分发；其余功能组由入口持有。 */
public abstract class SchoolTargetBase extends HookGroup implements SchoolTarget {
    protected SchoolTargetBase(String name, String packageName) {
        super(name);
        this.packageName = packageName;
    }

    private final String packageName;

    @Override
    public final String packageName() {
        return packageName;
    }
}
