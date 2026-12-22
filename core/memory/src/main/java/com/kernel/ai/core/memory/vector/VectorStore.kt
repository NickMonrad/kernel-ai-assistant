package com.kernel.ai.core.memory.vector

interface VectorStore {
    /** Create the vec0 virtual table if it doesn't exist. */
    fun createTable(tableName: String, dimensions: Int)

    /** Insert or replace a vector for the given rowId. */
    fun upsert(tableName: String, rowId: Long, embedding: FloatArray)

    /** Delete the vector with the given rowId. */
    fun delete(tableName: String, rowId: Long)

    /** Return the k nearest neighbours to the query embedding. */
    fun search(tableName: String, query: FloatArray, k: Int): List<VectorSearchResult>

    /**
     * Return the k nearest neighbours to the query, considering only the rows in [rowIds]. The filter runs inside
     * the search, so the result does not depend on how many other rows the table holds (#2875).
     */
    fun searchInRowIds(tableName: String, query: FloatArray, k: Int, rowIds: List<Long>): List<VectorSearchResult>

    /** Drop the vec0 virtual table. */
    fun dropTable(tableName: String)
}
