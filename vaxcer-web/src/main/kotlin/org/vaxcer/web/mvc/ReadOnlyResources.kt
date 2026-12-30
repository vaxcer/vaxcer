package org.vaxcer.web.mvc

import org.vaxcer.core.pagination.PageRequest
import org.vaxcer.openapi.ApiResponse
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.error.ResponseStatusException
import org.vaxcer.web.http.HttpStatus

/**
 * Adds a paged GET route at the path of the implementing controller. [T] is the response DTO.
 * Implement [LookupResource] as well to add a lookup by ID.
 *
 * ```
 * @Controller
 * @RequestMapping("/books")
 * class Books(service: BookService) : ListResource<Book>, LookupResource<Long, Book> {
 *     override val listItems = service::list
 *     override val findItem = service::find
 * }
 * ```
 *
 * The references in this example require suspend service methods.
 * For other methods, declare the property type and call the service in a lambda. If the method blocks, add `@Blocking` to the controller.
 */
public interface ListResource<T : Any> {
    /** Returns the items on the requested page. */
    public val listItems: suspend (PageRequest) -> List<T>

    /** Handles the list route. An override must declare its own mapping. */
    @GetMapping
    public suspend fun list(page: PageRequest): List<T> = listItems(page)
}

/**
 * Adds a GET route at `/{id}` below the path of the implementing controller. [T] is the response DTO.
 * [ID] must be a type that `@PathVariable` can convert. See [ListResource] for an example.
 */
public interface LookupResource<ID : Any, T : Any> {
    /** Returns the item with the given ID, or null to respond with 404. */
    public val findItem: suspend (ID) -> T?

    /** Handles the lookup route. An override must declare its own mapping. */
    @GetMapping("/{id}")
    @ApiResponse(status = 404, description = "Resource not found")
    public suspend fun find(@PathVariable("id") id: ID): T =
        findItem(id) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Resource not found")
}
