package com.keirogrid.merchant.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

@Entity
@Table(name="stores")
public class StoreEntity {
    @Id private UUID id;
    @Column(name="merchant_id",nullable=false) private UUID merchantId;
    @Column(nullable=false,length=100) private String name;
    @Column(nullable=false,length=500) private String description;
    @Column(name="website_url",length=2048) private String website;
    @Column(name="support_email",nullable=false,length=254) private String supportEmail;
    @Column(nullable=false,length=20) private String status;
    @Version @Column(nullable=false) private Long version;
    @Column(name="created_at",nullable=false) private OffsetDateTime createdAt;
    @Column(name="updated_at",nullable=false) private OffsetDateTime updatedAt;
    protected StoreEntity() {}
    public StoreEntity(UUID id,UUID merchantId,String name,String description,String website,String supportEmail) {
        this.id=id;this.merchantId=merchantId;this.name=name;this.description=description;this.website=website;
        this.supportEmail=supportEmail;status="ACTIVE";createdAt=OffsetDateTime.now(ZoneOffset.UTC);updatedAt=createdAt;
    }
    public UUID getId(){return id;}
    public String getName(){return name;}
    public String getDescription(){return description;}
    public String getWebsite(){return website;}
    public String getSupportEmail(){return supportEmail;}
    public String getStatus(){return status;}
    public Long getVersion(){return version;}
}
