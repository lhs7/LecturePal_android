package com.lecturepal.app.core

import kotlinx.coroutines.CancellationException

/**
 * 协程取消必须继续向上传播。
 *
 * CancellationException 是 Exception 的子类，`catch (e: Exception)` 会把它一并吞掉：
 * 协程被取消被误判成业务失败，于是写 FAILED 状态、覆盖已完成的子任务、返回
 * Result.failure。Worker 里这样写等于把「取消」变成「处理失败」，WorkManager 的
 * 取消语义失效，会话也永远不会被中断恢复逻辑重试。
 *
 * 用法：可能接收到取消的 suspend 方法，在 `catch (e: Exception)` 的第一行调用。
 * 只需要资源释放的 finally 分支不需要它——finally 本来就会执行。
 *
 * 注意 withTimeout 的 TimeoutCancellationException 也属于 CancellationException：
 * 需要把「超时」当成业务结果处理的调用点，必须先 catch TimeoutCancellationException。
 */
fun Throwable.rethrowIfCancellation() {
    if (this is CancellationException) throw this
}
