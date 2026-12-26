package dev.bbsfusion.core;

import java.io.IOException;

/** The site requires user interaction before native reading can continue. */
public final class SiteVerificationRequired extends IOException {
    public SiteVerificationRequired() {
        super("请在原站完成验证后重试。");
    }
}
