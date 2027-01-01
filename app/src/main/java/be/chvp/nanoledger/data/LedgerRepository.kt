package be.chvp.nanoledger.data

import android.app.Application
import android.net.Uri
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.map
import be.chvp.nanoledger.data.parser.extractTransactions
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LedgerRepository
    @Inject
    constructor(
        private val context: Application,
    ) {
        private val _fileContents = MutableLiveData<List<String>>(emptyList())
        val fileContents: LiveData<List<String>> = _fileContents
        private val _transactions = MutableLiveData<List<Transaction>>(emptyList())
        val transactions: LiveData<List<Transaction>> = _transactions
        val accounts: LiveData<Set<String>> =
            transactions.map { txs ->
                val result = HashSet<String>()
                txs.forEach { tx -> result.addAll(tx.postings.mapNotNull { p -> p.account }) }
                result
            }
        val payees: LiveData<Set<String>> =
            transactions.map { txs ->
                HashSet(
                    txs.map { tx -> tx.payee }.filter { payee -> payee != null }.map { payee -> payee!! },
                )
            }
        val notes: LiveData<Set<String>> =
            transactions.map { txs ->
                HashSet(
                    txs.map { tx -> tx.note }.filter { note -> note != null }.map { note -> note!! },
                )
            }

        fun matches(fileUri: Uri): Boolean {
            val result = ArrayList<String>()
            fileUri
                .let { context.contentResolver.openInputStream(it) }
                ?.let { BufferedReader(InputStreamReader(it)) }
                ?.use { reader ->
                    var line = reader.readLine()
                    while (line != null) {
                        result.add(line)
                        line = reader.readLine()
                    }
                }
            return result == fileContents.value
        }

        suspend fun deleteTransaction(
            fileUri: Uri,
            transaction: Transaction,
            onFinish: suspend () -> Unit,
            onMismatch: suspend () -> Unit,
            onWriteError: suspend (IOException) -> Unit,
            onReadError: suspend (Exception) -> Unit,
        ) {
            try {
                if (!matches(fileUri)) {
                    onMismatch()
                } else {
                    context.contentResolver
                        .openOutputStream(fileUri, "wt")
                        ?.let { OutputStreamWriter(it) }
                        ?.use {
                            fileContents.value!!.forEachIndexed { i, line ->
                                if (i >= transaction.firstLine && i <= transaction.lastLine) {
                                    return@forEachIndexed
                                }
                                // If the line after the transaction is empty, consider it a
                                // divider for the next transaction and skip it as well
                                if (i == transaction.lastLine + 1 && line == "") {
                                    return@forEachIndexed
                                }
                                it.write("${line}\n")
                            }
                        }
                    readFrom(fileUri, onFinish, onReadError)
                }
            } catch (e: IOException) {
                onWriteError(e)
            }
        }

        suspend fun replaceTransaction(
            fileUri: Uri,
            transaction: Transaction,
            text: String,
            onFinish: suspend () -> Unit,
            onMismatch: suspend () -> Unit,
            onWriteError: suspend (IOException) -> Unit,
            onReadError: suspend (Exception) -> Unit,
        ) {
            try {
                if (!matches(fileUri)) {
                    onMismatch()
                } else {
                    context.contentResolver
                        .openOutputStream(fileUri, "wt")
                        ?.let { OutputStreamWriter(it) }
                        ?.use {
                            fileContents.value!!.forEachIndexed { i, line ->
                                // If we encounter the first line of the transaction, write out the replacement
                                if (i == transaction.firstLine) {
                                    it.write(text)
                                    return@forEachIndexed
                                }

                                // Just skip all the next lines
                                if (i > transaction.firstLine && i <= transaction.lastLine) {
                                    return@forEachIndexed
                                }

                                // If the line after the transaction is empty, consider it a
                                // divider for the next transaction and skip it as well
                                if (i == transaction.lastLine + 1 && line == "") {
                                    return@forEachIndexed
                                }
                                it.write("${line}\n")
                            }
                        }
                    readFrom(fileUri, onFinish, onReadError)
                }
            } catch (e: IOException) {
                onWriteError(e)
            }
        }

        suspend fun appendTo(
            fileUri: Uri,
            text: String,
            onFinish: suspend () -> Unit,
            onMismatch: suspend () -> Unit,
            onWriteError: suspend (IOException) -> Unit,
            onReadError: suspend (Exception) -> Unit,
        ) {
            try {
                if (!matches(fileUri)) {
                    onMismatch()
                } else {
                    context.contentResolver
                        .openOutputStream(fileUri, "wt")
                        ?.let { OutputStreamWriter(it) }
                        ?.use {
                            fileContents.value!!.forEach { line ->
                                it.write("${line}\n")
                            }
                            if (!fileContents.value!!.isEmpty() && fileContents.value!!.last() != "") {
                                it.write("\n")
                            }
                            it.write(text)
                        }
                    readFrom(fileUri, onFinish, onReadError)
                }
            } catch (e: IOException) {
                onWriteError(e)
            }
        }

        suspend fun readFrom(
            fileUri: Uri,
            onFinish: suspend () -> Unit,
            onReadError: suspend (Exception) -> Unit,
        ) {
            try {
                val result = ArrayList<String>()
                val contentResolver = context.contentResolver!!
                var inputStream: InputStream?
                try {
                    inputStream = contentResolver.openInputStream(fileUri)
                } catch (e: NullPointerException) {
                    // Work-around for Nextcloud throwing a NullPointerException
                    // when accessing a file from a removed account.
                    onReadError(e)
                    return
                }
                inputStream
                    ?.let { BufferedReader(InputStreamReader(it)) }
                    ?.use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            result.add(line)
                            line = reader.readLine()
                        }
                    }
                val extracted = extractTransactions(result)
                _fileContents.postValue(result)
                _transactions.postValue(extracted)
                onFinish()
            } catch (e: IOException) {
                onReadError(e)
            } catch (e: SecurityException) {
                onReadError(e)
            } catch (e: IllegalArgumentException) {
                // Some document providers throw IllegalArgumentException for
                // document IDs they cannot resolve; report it instead of
                // crashing.
                onReadError(e)
            }
        }
    }
