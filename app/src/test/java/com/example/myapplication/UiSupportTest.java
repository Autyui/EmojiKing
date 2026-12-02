package com.example.myapplication;

import android.content.ActivityNotFoundException;

import com.google.gson.JsonSyntaxException;

import org.junit.Test;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.SocketTimeoutException;

import static org.junit.Assert.assertEquals;

/** 验证报错分类与可读错误提取逻辑。 */
public class UiSupportTest {
    @Test
    public void classifyFailureMapsExceptionCauses() {
        assertEquals("授权不足", UiSupport.classifyFailure(
                new IOException(new SecurityException("denied"))));
        assertEquals("资源缺失", UiSupport.classifyFailure(
                new FileNotFoundException("missing")));
        assertEquals("网络失败", UiSupport.classifyFailure(
                new SocketTimeoutException("timeout")));
        assertEquals("协议不符", UiSupport.classifyFailure(
                new JsonSyntaxException("bad json")));
        assertEquals("目标应用不可用", UiSupport.classifyFailure(
                new ActivityNotFoundException("no target")));
        assertEquals("输入无效", UiSupport.classifyFailure(
                new IllegalArgumentException("bad arg")));
        assertEquals("业务限制", UiSupport.classifyFailure(
                new IllegalStateException("limit")));
        assertEquals("读写失败", UiSupport.classifyFailure(
                new IOException("disk")));
        assertEquals("读写失败", UiSupport.classifyFailure(
                new android.database.sqlite.SQLiteFullException()));
    }

    @Test
    public void readableMessageFallsBackForBlankMessages() {
        assertEquals("未知错误", UiSupport.readableMessage(new IOException("")));
        assertEquals("未知错误", UiSupport.readableMessage(new IOException((String) null)));
        assertEquals("写入失败", UiSupport.readableMessage(new IOException("  写入失败  ")));
    }
}
