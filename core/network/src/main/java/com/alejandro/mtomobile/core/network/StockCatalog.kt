package com.alejandro.mtomobile.core.network

import kotlinx.serialization.Serializable
import retrofit2.http.GET
import retrofit2.http.Query

/* El catálogo de mto-stock: solo lo que hace falta para elegir. Lo comparten producción y mantenimiento. */

@Serializable
data class StockMaterialDto(val id: String, val code: String = "", val name: String = "", val unitOfMeasure: String? = null)

@Serializable
data class StockWarehouseDto(val id: String, val code: String = "", val name: String = "")

/**
 * Los catálogos de mto-stock, para apuntar material (`stock-read`). Su lista no tiene orden por defecto:
 * viaja siempre, con el id para desempatar, o una fila podría salir en dos páginas o en ninguna.
 */
interface StockApi {

    @GET("api/stock/materials?active=true&sort=code,asc&sort=id,asc")
    suspend fun materials(@Query("page") page: Int, @Query("size") size: Int): PageDto<StockMaterialDto>

    @GET("api/stock/warehouses?active=true&sort=code,asc&sort=id,asc")
    suspend fun warehouses(@Query("page") page: Int, @Query("size") size: Int): PageDto<StockWarehouseDto>
}
