package com.example.springbootpostgresapi.service;

import com.example.springbootpostgresapi.dto.CreateProductRequest;
import com.example.springbootpostgresapi.dto.UpdateProductRequest;
import com.example.springbootpostgresapi.entity.Product;
import com.example.springbootpostgresapi.repository.ProductRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class ProductService {

    private final ProductRepository productRepository;
    private final AuditEventService auditEventService;

    public List<Product> getAllProducts(Long organizationId) {
        return productRepository.findByOrganizationIdOrderById(organizationId);
    }

    public Product getProductById(Long id, Long organizationId) {
        return productRepository.findByIdAndOrganizationId(id, organizationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found"));
    }

    @Transactional
    public Product createProduct(CreateProductRequest request, Long organizationId, String actor) {
        String sku = request.sku().trim().toUpperCase();
        if (productRepository.existsByOrganizationIdAndSkuIgnoreCase(organizationId, sku)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "SKU already exists");
        }

        Product product = Product.builder()
                .organizationId(organizationId)
                .sku(sku)
                .name(request.name())
                .description(request.description())
                .price(request.price())
                .stock(request.stock())
                .isEssential(false)
                .defaultReorderThreshold(0)
                .build();

        Product saved = productRepository.save(product);
        auditEventService.log(organizationId, "CREATE", "PRODUCT", saved.getId(), null, actor, "Created SKU " + saved.getSku() + " at price " + saved.getPrice());
        return saved;
    }

    @Transactional
    public Product updateProduct(Long id, UpdateProductRequest request, Long organizationId, String actor) {
        Product existingProduct = getProductById(id, organizationId);

        // Price changes need review: create a pricing proposal instead.
        if (existingProduct.getPrice().compareTo(request.price()) != 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Price cannot be changed here, create a pricing proposal");
        }

        String sku = request.sku().trim().toUpperCase();
        if (!existingProduct.getSku().equalsIgnoreCase(sku) && productRepository.existsByOrganizationIdAndSkuIgnoreCase(organizationId, sku)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "SKU already exists");
        }

        existingProduct.setSku(sku);
        existingProduct.setName(request.name());
        existingProduct.setDescription(request.description());
        existingProduct.setStock(request.stock());
        existingProduct.setIsEssential(existingProduct.getIsEssential() != null ? existingProduct.getIsEssential() : false);
        existingProduct.setDefaultReorderThreshold(existingProduct.getDefaultReorderThreshold() != null ? existingProduct.getDefaultReorderThreshold() : 0);

        Product saved = productRepository.save(existingProduct);
        auditEventService.log(organizationId, "UPDATE", "PRODUCT", saved.getId(), null, actor, "Updated SKU " + saved.getSku());
        return saved;
    }

    @Transactional
    public void deleteProduct(Long id, Long organizationId, String actor) {
        Product product = getProductById(id, organizationId);
        try {
            productRepository.delete(product);
            productRepository.flush();
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Product has inventory or order history and cannot be deleted");
        }
        auditEventService.log(organizationId, "DELETE", "PRODUCT", id, null, actor, "Deleted SKU " + product.getSku());
    }
}
