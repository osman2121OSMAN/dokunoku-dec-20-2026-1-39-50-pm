package com.master.sandbox.core.stub

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri

abstract class BaseStubContentProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}

class StubContentProviderP1 : BaseStubContentProvider()
class StubContentProviderP2 : BaseStubContentProvider()
class StubContentProviderP3 : BaseStubContentProvider()
class StubContentProviderP4 : BaseStubContentProvider()
class StubContentProviderP5 : BaseStubContentProvider()
class StubContentProviderP6 : BaseStubContentProvider()
class StubContentProviderP7 : BaseStubContentProvider()
class StubContentProviderP8 : BaseStubContentProvider()
