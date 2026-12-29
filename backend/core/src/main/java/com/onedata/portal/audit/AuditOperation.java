package com.onedata.portal.audit;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 声明受操作审计覆盖的 HTTP 命令入口，在角色与空间校验前打开单次审计上下文。 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AuditOperation {
    String category();
    String action();
    String objectType() default "";
}
