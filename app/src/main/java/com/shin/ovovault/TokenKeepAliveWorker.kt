package com.shin.ovovault

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

class TokenKeepAliveWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {

    override fun doWork(): Result {
        val accounts = VaultStorage.getAccounts(applicationContext)
        for (acc in accounts) {
            val latest = if (VaultStorage.isTokenExpiringSoon(acc.authToken, 720L)) {
                OvoApiClient.refreshTokenIfPossible(applicationContext, acc) ?: acc
            } else {
                acc
            }
            val (ok, cash, pts) = OvoApiClient.fetchBalance(applicationContext, latest)
            if (ok) {
                VaultStorage.upsertAccount(
                    applicationContext,
                    latest.copy(ovoCash = cash, ovoPoints = pts, lastUpdated = System.currentTimeMillis())
                )
            }
        }
        return Result.success()
    }
}