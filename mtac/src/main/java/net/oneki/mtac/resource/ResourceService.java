package net.oneki.mtac.resource;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import net.oneki.mtac.core.service.RelationService;
import net.oneki.mtac.core.service.security.PermissionService;
import net.oneki.mtac.framework.cache.ResourceRegistry;
import net.oneki.mtac.framework.introspect.ResourceField;
import net.oneki.mtac.framework.query.FilterCriteria;
import net.oneki.mtac.framework.query.Query;
import net.oneki.mtac.framework.repository.ResourceRepository;
import net.oneki.mtac.framework.service.MapperService;
import net.oneki.mtac.framework.util.resource.R;
import net.oneki.mtac.model.core.Constants;
import net.oneki.mtac.model.core.dto.UpsertResponse;
import net.oneki.mtac.model.core.resource.SearchDto;
import net.oneki.mtac.model.core.util.exception.BusinessException;
import net.oneki.mtac.model.core.util.exception.ForbiddenException;
import net.oneki.mtac.model.core.util.exception.NotFoundException;
import net.oneki.mtac.model.core.util.security.SecurityContext;
import net.oneki.mtac.model.framework.Page;
import net.oneki.mtac.model.resource.LinkType;
import net.oneki.mtac.model.resource.Resource;
import net.oneki.mtac.model.resource.UpsertRequest;

@RequiredArgsConstructor
public abstract class ResourceService<U extends UpsertRequest, E extends Resource> {
    public enum Action {
        Create, Update, Delete
    }

    @Autowired
    protected ResourceRepository resourceRepository;
    @Autowired
    protected PermissionService permissionService;
    @Autowired
    protected DefaultMapperService mapperService;
    @Autowired
    protected SecurityContext securityContext;
    @Autowired
    protected RelationService relationService;
    /** Relations of an upsert request resolved by another rule than the read with the rights of the user. */
    @Autowired(required = false)
    protected List<RequestRelationResolver> requestRelationResolvers;

    public abstract Class<E> getEntityClass();

    public abstract Class<U> getRequestClass();

    /**
     * Base method to convert a create request to an actual resource
     * This method
     * - tries to map the request to an entity (actually only fields shared between
     * the request and the entity)
     * - checks if the requester can create this kind of entity in the tenant
     * - labelizes the entity
     * - checks if the entity label is unique (in the scope defined by the schema)
     *
     * Any custom mapper should first call this base method and then map manually
     * additional fields that are not
     * common to both the request and the entity
     *
     * @param request:     The create request object
     * @param entityClass: The target entity class
     * @return The entity
     */
    public E toCreateEntity(U request) {
        var entityClass = getEntityClass();
        try {
            E entity = getMapperService().toEntity(request, entityClass.getDeclaredConstructor().newInstance());
            if (!permissionService.hasCreatePermission(entity.getTenantLabel(),
                    entity.getSchemaLabel())) {
                throw new ForbiddenException(
                        "The creation of the entity " + entityClass.getSimpleName() + " with label " + entity.getLabel()
                                + " in tenant " + entity.getTenantLabel() + " is forbidden for user "
                                + securityContext.getUsername());
            }

            // check uniqueness
            var uniqueInScope = ResourceRegistry.getUniqueInScope(entityClass);
            if (!resourceRepository.isUnique(entity.getLabel(), entity.getTenantLabel(), entityClass, uniqueInScope)) {
                throw new BusinessException("RESOURCE_ALREADY_EXISTS",
                        "Resource with label " + entity.getLabel() + " already exists");
            }
            return entity;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("INTERNAL_ERROR",
                    "Error creating entity " + entityClass.getSimpleName() + ": " + e.getMessage(), e);
        }
    }

    /**
     * Base method to convert an update request to an actual entity
     * This method
     * - get the current entity from the DB (and checks if the requester can access
     * it)
     * - checks if the requester can update this entity
     * - tries to map the request to the entity (actually only fields shared between
     * the request and the entity)
     * if a field is not defined in the request, the field from the entity is kept
     *
     * Any custom mapper should first call this base method and then map manually
     * additional fields that are not
     * common to both the request and the entity
     *
     * @param request:     The update request object
     * @param entityClass: The target entity class
     * @return The entity
     */
    public E toUpdateEntity(String uid, U request) {
        var entityClass = getEntityClass();
        try {
            E entity = getByUid(uid);
            if (entity == null) {
                throw new NotFoundException(
                        "Cannot find resource with uid " + uid);
            }

            entity = getMapperService().toEntity(request, entity);
            if (!permissionService.hasPermission(entity, "update")) {
                throw new ForbiddenException(
                        "The update of the entity " + entityClass.getSimpleName() + " with label " + entity.getLabel()
                                + " in tenant " + entity.getTenantLabel() + " is forbidden for user "
                                + securityContext.getUsername());
            }
            return entity;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("INTERNAL_ERROR",
                    "Error updating entity " + entityClass.getSimpleName() + ": " + e.getMessage(), e);
        }
    }

    public U toUpsertRequest(E entity) {
        if (entity == null) {
            return null;
        }
        var requestClass = getRequestClass();
        try {
            return getMapperService().toUpsertRequest(requestClass.getDeclaredConstructor().newInstance(), entity);
        } catch (Exception e) {
            throw new BusinessException("INTERNAL_ERROR",
                    "Error creating entity " + requestClass.getSimpleName() + ": " + e.getMessage(), e);
        }
    }

    // public <T extends ResourceEntity> T toDeleteEntity(String tenantLabel, String
    // label, Class<T> entityClass) {
    // try {
    // var entity = resourceRepository.getByLabel(label, tenantLabel, entityClass);
    // if (entity == null) {
    // return null;
    // }
    // if (!permissionService.hasPermission(entity, "delete")) {
    // throw new ForbiddenException(
    // "The deletion of the entity " + entityClass.getSimpleName() + " with label "
    // + entity.getLabel()
    // + " in tenant " + entity.getTenant().getLabel() + " is forbidden for user "
    // + securityContext.getUsername());
    // }
    // return entity;
    // } catch (BusinessException e) {
    // throw e;
    // } catch (Exception e) {
    // throw new BusinessException("INTERNAL_ERROR",
    // "Error updating entity " + entityClass.getSimpleName() + ": " +
    // e.getMessage(), e);
    // }
    // }

    /**
     * Persists a new entity in the DB
     *
     * @param tenantLabel:    the label of the tenant containing the entity
     * @param resourceEntity: The entity to persist
     * @return The entity containing the auto generated id
     */
    // public <T extends Resource> T create(String tenantLabel, T resourceEntity) {
    // var tenant = Cache.getInstance().getTenantByLabel(tenantLabel);
    // resourceEntity.setTenant(tenantLabel);
    // return create(resourceEntity);
    // }

    //@Transactional
    public UpsertResponse<E> create(U request) {
        E entity = toCreateEntity(request);
        return create(entity);
    }

    //@Transactional
    public UpsertResponse<E> update(String uid, U request) {
        E entity = toUpdateEntity(uid, request);
        return update(entity);
    }

    /**
     * Persists a new entity in the DB
     *
     * This method verifies that the requester has the permission to create this
     * kind
     * of entity in the selected tenant
     *
     * @param resourceEntity: The entity to persist
     * @return The entity containing the auto generated id
     */
    //@Transactional
    public UpsertResponse<E> create(E resourceEntity) {
        boolean status = false;
        E createdEntity = null;
        try {
            if (resourceEntity.getTenantId() != null || resourceEntity.getTenantLabel() != null) {
                R.fillMeta(resourceEntity);
            } else {
                throw new BusinessException("INVALID_ENTITY", "The entity " + resourceEntity + " must have a tenant");
            }
            // Verify if the user has the permission to create the resource
            if (!permissionService.hasCreatePermission(resourceEntity.getTenantLabel(),
                    resourceEntity.getSchemaLabel())) {
                throw new BusinessException("FORBIDDEN", "Forbidden access");
            }
            createdEntity = resourceRepository.create(resourceEntity);
            status = true;
            return UpsertResponse.<E>builder()
                    .status(UpsertResponse.Status.Success)
                    .resource(createdEntity)
                    .build();
        } finally {
            audit(createdEntity != null ? createdEntity : resourceEntity, null, Action.Create, status, false);
        }

    }

    //@Transactional
    public UpsertResponse<E> createUnsecure(E resourceEntity) {
        boolean status = false;
        E createdEntity = null;
        try {
            if (resourceEntity.getTenantId() != null || resourceEntity.getTenantLabel() != null) {
                R.fillMeta(resourceEntity);
            } else {
                throw new BusinessException("INVALID_ENTITY", "The entity " + resourceEntity + " must have a tenant");
            }
            createdEntity = resourceRepository.create(resourceEntity);
            status = true;
            return UpsertResponse.<E>builder()
                    .status(UpsertResponse.Status.Success)
                    .resource(createdEntity)
                    .build();
        } finally {
            //audit(createdEntity != null ? createdEntity : resourceEntity, null, Action.Create, status, true);
        }
    }

    //@Transactional
    public Integer createLink(Integer sourceId, Integer targetTenantId, LinkType linkType, boolean pub) {
        var sourceEntity = resourceRepository.getById(sourceId, Resource.class);
        if (sourceEntity == null) {
            throw new ForbiddenException(
                    "Failed to create link because source with id=" + sourceId + " was not found");
        }
        return createLink(sourceEntity, targetTenantId, linkType, pub);
    }

    //@Transactional
    public Integer createLink(Resource sourceEntity, Integer targetTenantId, LinkType linkType, boolean pub) {
        // Do we need to check permission ?
        return resourceRepository.createLink(sourceEntity, targetTenantId, linkType, pub,
                securityContext.getUsername());
    }

    /**
     * Persists the changes made on an entity in the DB
     *
     * This method verifies that the requester has the permission to update the
     * entity
     *
     * @param resourceEntity: The entity to persist
     * @return void
     */
    //@Transactional
    public UpsertResponse<E> update(E resourceEntity) {
        var currentResource = getById(resourceEntity.getId());
        boolean status = false;
        try {
            if (resourceEntity.getUpdatedBy() == null) {
                resourceEntity.setUpdatedBy(securityContext.getUsername());
            }
            // Verify if the user has the permission to update the resource
            if (!permissionService.hasPermission(resourceEntity.getId(), "update")) {
                throw new BusinessException("FORBIDDEN", "Forbidden access");
            }
            resourceRepository.update(resourceEntity);
            status = true;
            return UpsertResponse.<E>builder()
                    .status(UpsertResponse.Status.Success)
                    .resource(resourceEntity)
                    .build();
        } finally {
            audit(resourceEntity, currentResource, Action.Update, status, false);
        }

    }

    public UpsertResponse<E> updateUnsecure(E resourceEntity) {
        try {
            if (resourceEntity.getUpdatedBy() == null) {
                resourceEntity.setUpdatedBy(securityContext != null ? securityContext.getUsername() : "");
            }
            resourceRepository.update(resourceEntity);
            return UpsertResponse.<E>builder()
                    .status(UpsertResponse.Status.Success)
                    .resource(resourceEntity)
                    .build();
        } finally {
            // audit(resourceEntity, currentResource, Action.Update, status, true);
        }
    }

    /**
     * Delete an entity by its internal id
     *
     *
     * @param id:          The id of the entity
     * @param entityClass: the class of the entity
     * @return void
     */
    //@Transactional
    public UpsertResponse<Void> deleteById(Integer id) {
        E entity = resourceRepository.getById(id, getEntityClass());
        if (entity == null) {
            throw new NotFoundException("Resource with id=" + id + " not found");
        }
        return delete(entity);
    }

    public UpsertResponse<Void> deleteLinkById(Integer linkId) {
        E entity = resourceRepository.getById(linkId, getEntityClass());
        if (entity == null) {
            throw new NotFoundException("Resource with id=" + linkId + " not found");
        }
        return deleteLink(entity);
    }    

    //@Transactional
    public UpsertResponse<Void> deleteByIdUnsecure(Integer id) {
        resourceRepository.delete(id);
        return UpsertResponse.<Void>builder()
                .status(UpsertResponse.Status.Success)
                .build();
    }

    //@Transactional
    public UpsertResponse<Void> deleteByIdsUnsecure(List<Integer> ids) {
        resourceRepository.delete(ids);
        return UpsertResponse.<Void>builder()
                .status(UpsertResponse.Status.Success)
                .build();
    }

    //@Transactional
    public UpsertResponse<Void> deleteByUid(String uid) {
        return deleteById(Resource.fromUid(uid));
    }

    public UpsertResponse<Void> deleteLinkByUid(String linkUid) {
        return deleteLinkById(Resource.fromUid(linkUid));
    }

    //@Transactional
    public UpsertResponse<Void> deleteByUidUnsecure(String uid) {
        return deleteByIdUnsecure(Resource.fromUid(uid));
    }

    //@Transactional
    public UpsertResponse<Void> deleteByUidsUnsecure(List<String> uids) {
        if (uids != null && !uids.isEmpty()) {
            deleteByIdsUnsecure(uids.stream().map(Resource::fromUid).toList());
        }

        return UpsertResponse.<Void>builder()
                .status(UpsertResponse.Status.Success)
                .build();
    }

    /**
     * Delete an entity
     *
     * This method verifies first that the requester can delete the entity
     *
     * @param resourceEntity: the entity to delete
     * @return void
     */
    @Transactional
    public UpsertResponse<Void> delete(E resourceEntity) {
        boolean status = false;
        try {
            if (resourceEntity == null) {
                return UpsertResponse.<Void>builder()
                        .status(UpsertResponse.Status.Success)
                        .build();
            }
            // Verify if the user has the permission to delete the resource
            if (!permissionService.hasPermission(resourceEntity.getId(), "delete")) {
                throw new BusinessException("FORBIDDEN", "Forbidden access");
            }
            resourceRepository.delete(resourceEntity.getId());
            status = true;
            return UpsertResponse.<Void>builder()
                    .status(UpsertResponse.Status.Success)
                    .build();
        } finally {
            audit(resourceEntity, null, Action.Delete, status, false);
        }
    }

    @Transactional
    public UpsertResponse<Void> deleteLink(E resourceEntity) {
        // The entity is the real entity and not the virtual resource representing the link
        // First we have to check if there is a linkId, if not -> we refuse
        boolean status = false;
        try {
            if (resourceEntity == null) {
                return UpsertResponse.<Void>builder()
                        .status(UpsertResponse.Status.Success)
                        .build();
            }
            if (resourceEntity.getLinkId() == null) {
                throw new BusinessException("FORBIDDEN", "Forbidden access");
            }
            // Verify if the user has the permission to delete the resource
            if (!permissionService.hasPermission(resourceEntity, "delete", false)) {
                throw new BusinessException("FORBIDDEN", "Forbidden access");
            }
            resourceRepository.delete(resourceEntity.getLinkId());
            status = true;
            return UpsertResponse.<Void>builder()
                    .status(UpsertResponse.Status.Success)
                    .build();
        } finally {
            audit(resourceEntity, null, Action.Delete, status, false);
        }
    }

    /**
     * Get an entity by its id
     *
     * @param id:                 the id of the entity
     * @param resultContentClass: the class of the entity
     * @return the entity
     */
    public E getById(Integer id) {
        return getById(id, null);
    }

    public E getByIdUnsecure(Integer id) {
        return getByIdUnsecure(id, null);
    }

    public E getById(Integer id, Set<String> relations) {
        E result = resourceRepository.getById(id, getEntityClass());
        if (result == null) {
            throw new BusinessException("NOT_FOUND", "Resource not found");
        }

        if (relations != null) {
            relationService.populateSingleResourceRelations(result, relations);
        }

        return result;
    }

    public List<E> getByIds(List<Integer> ids, Set<String> relations) {
        var allResources = resourceRepository.getByIds(ids, getEntityClass());

        // Remove links from the result if there are some
        // A link has the same id as the resource, so we just need to remove duplicate ids and keep the first one
        var seenIds = new HashSet<Integer>();
        var resources = allResources.stream()
                .filter(resource -> {
                    if (seenIds.contains(resource.getId())) {
                        return false;
                    } else {
                        seenIds.add(resource.getId());
                        return true;
                    }
                })
                .toList();

        if (resources == null || resources.size() != ids.size()) {
            throw new BusinessException("NOT_FOUND", "Some resources were not found");
        }
        if (relations != null) {
            resources = relationService.populateRelations(resources, relations);
        }
        return resources;
    }

    public E getByIdUnsecure(Integer id, Set<String> relations) {
        E result = resourceRepository.getByIdUnsecure(id, getEntityClass());
        if (result == null) {
            throw new BusinessException("NOT_FOUND", "Resource not found");
        }

        if (relations != null) {
            relationService.populateSingleResourceRelationsUnsecure(result, relations);
        }

        return result;
    }

    /**
     * Get an entity by its tenant, schema, label
     *
     * @param tenantLabel:        the label of the tenant
     * @param label:              the label of the entity
     * @param resultContentClass: the class of the entity
     * @return the entity
     */
    public E getByLabel(String label, String tenantLabel) {
        return getByLabel(label, tenantLabel, null);
    }

    public E getByLabelUnsecure(String label, String tenantLabel) {
        return getByLabelUnsecure(label, tenantLabel, null);
    }    

    public E getByUniqueLabel(String label) {
        E result = resourceRepository.getByUniqueLabel(label, getEntityClass());
        if (result == null) {
            throw new BusinessException("NOT_FOUND", "Resource not found");
        }
        return result;
    }

    public Integer getLinkTenantId(Integer id) {
        return resourceRepository.getTenantId(id);
    }

    public E getByUniqueLabelOrReturnNull(String label) {
        return resourceRepository.getByUniqueLabel(label, getEntityClass());
    }

    public <Result extends Resource> Result getByUniqueLabelUnsecureOrReturnNull(String label, Set<String> relations,
            Class<Result> resultContentClass) {
        var result = resourceRepository.getByUniqueLabelUnsecure(label, resultContentClass);
        if (result != null && relations != null) {
            relationService.populateSingleResourceRelationsUnsecure(result, relations);
        }

        return result;
    }

    public E getByUniqueLabelUnsecureOrReturnNull(String label) {
        return getByUniqueLabelUnsecureOrReturnNull(label, null, getEntityClass());
    }

    public <Result extends Resource> Result getByUniqueLabelUnsecureOrReturnNull(String label,
            Class<Result> resultContentClass) {
        return getByUniqueLabelUnsecureOrReturnNull(label, null, resultContentClass);
    }

    public E getByUniqueLabelUnsecureOrReturnNull(String label, Set<String> relations) {
        return getByUniqueLabelUnsecureOrReturnNull(label, relations, getEntityClass());
    }

    public E getByLabel(String label, String tenantLabel, Set<String> relations) {
        E result = resourceRepository.getByLabel(label, tenantLabel, getEntityClass());
        if (result == null) {
            throw new BusinessException("NOT_FOUND", "Resource not found");
        }

        if (relations != null) {
            relationService.populateSingleResourceRelations(result, relations);
        }

        return result;
    }

    public E getByLabelUnsecure(String label, String tenantLabel, Set<String> relations) {
        E result = resourceRepository.getByLabelUnsecure(label, tenantLabel, getEntityClass());
        if (result == null) {
            throw new BusinessException("NOT_FOUND", "Resource not found");
        }

        if (relations != null) {
            relationService.populateSingleResourceRelationsUnsecure(result, relations);
        }

        return result;
    }    

    public E getByUid(String uid) {
        return getById(Resource.fromUid(uid), null);
    }

    public E getByUid(String uid, Set<String> relations) {
        return getById(Resource.fromUid(uid), relations);
    }

    public E getByUidUnsecure(String uid) {
        return getByIdUnsecure(Resource.fromUid(uid), null);
    }

    public E getByUidUnsecure(String uid, Set<String> relations) {
        return getByIdUnsecure(Resource.fromUid(uid), relations);
    }

    public U getRequestById(Integer id) {
        return getRequestById(id, null);
    }

    public U getRequestById(Integer id, Set<String> relations) {
        E entity = getById(id, relations);
        return toUpsertRequest(entity);
    }

    public U getRequestByUid(String uid) {
        return getRequestById(Resource.fromUid(uid), null);
    }

    public U getRequestByUid(String uid, Set<String> relations) {
        return getRequestById(Resource.fromUid(uid), relations);
    }

    // public E getByLabelOrUrn(String label) {
    // return getByLabelOrUrn(label, null);
    // }
    // public E getByLabelOrUrn(String label, Set<String> relations) {
    // E result = resourceRepository.getByLabelOrUrn(label, getEntityClass());
    // if (result == null) {
    // throw new BusinessException("NOT_FOUND", "Resource not found");
    // }

    // if (relations != null) {
    // relationService.populateSingleResourceRelations(result, relations);
    // }

    // return result;
    // }

    // public E getByLabelOrUrnUnsecure(String label) {
    // E result = resourceRepository.getByLabelOrUrnUnsecure(label,
    // getEntityClass());
    // if (result == null) {
    // throw new BusinessException("NOT_FOUND", "Resource not found");
    // }
    // return result;
    // }

    // public E getByUrn(String urn) {
    // return getByUrn(urn, null);
    // }
    // public E getByUrn(Urn urn) {
    // return getByUrn(urn.toString(), null);
    // }
    // public E getByUrn(String urn, Set<String> relations) {
    // E result = resourceRepository.getByUrn(urn, getEntityClass());
    // if (result == null) {
    // throw new BusinessException("NOT_FOUND", "Resource not found");
    // }

    // if (relations != null) {
    // relationService.populateSingleResourceRelations(result, relations);
    // }

    // return result;
    // }
    // public E getByUrn(Urn urn, Set<String> relations) {
    // return getByUrn(urn.toString(), relations);
    // }

    // public E getByUrnUnsecure(String urn) {
    // E result = resourceRepository.getByUrnUnsecure(urn, getEntityClass());
    // if (result == null) {
    // throw new BusinessException("NOT_FOUND", "Resource not found");
    // }
    // return result;
    // }
    // public E getByUrnUnsecure(Urn urn) {
    // return getByUrnUnsecure(urn.toString());
    // }

    /**
     * Get a list of entities
     *
     * @param query:              query used to filter / sort / limit the result
     * @param resultContentClass: the class of the entity
     * @return an entity page
     */

    public Page<E> list(Query query) {
        var resources = resourceRepository.listByTenantAndType(query.getTenant(), getEntityClass(), query);
        return asPage(resources, query, false);
    }

    public <C extends Resource> Page<C> list(Query query, Class<C> resultContentClass) {
        var resources = resourceRepository.listByTenantAndType(query.getTenant(), resultContentClass, query);
        return asPage(resources, query, false);
    }

    public List<E> listAll(Query query) {
        if (query.getLimit() == null) {
            query.setLimit(Constants.LIST_ALL_LIMIT);
        }
        var resources = list(query);
        return resources.getData() != null ? resources.getData() : List.of();
    }

    public Page<E> listUnsecure(Query query) {
        var resources = resourceRepository.listByTenantAndTypeUnsecure(query.getTenant(), getEntityClass(), query);
        return asPage(resources, query, true);
    }

    public Page<E> listUnsecureNoContent(Query query) {
        var resources = resourceRepository.listNoContentByTenantAndTypeUnsecure(query.getTenant(), getEntityClass(), query);
        return asPage(resources, query, true);
    }    

    public <C extends Resource> Page<C> listUnsecure(Query query, Class<C> resultContentClass) {
        var resources = resourceRepository.listByTenantAndTypeUnsecure(query.getTenant(), resultContentClass, query);
        return asPage(resources, query, true);
    }

    public <C extends Resource> Page<C> listUnsecureNocontent(Query query, Class<C> resultContentClass) {
        var resources = resourceRepository.listByTenantAndTypeUnsecure(query.getTenant(), resultContentClass, query);
        return asPage(resources, query, true);
    }    

    public List<E> listAllUnsecure(Query query) {
        if (query.getLimit() == null) {
            query.setLimit(Constants.LIST_ALL_LIMIT);
        }

        var resources = listUnsecure(query);
        return resources.getData() != null ? resources.getData() : List.of();
    }

    protected <C extends Resource> Page<C> asPage(List<C> resources, Query query, boolean unsecure) {
        var relationNames = query.getRelations();
        if (relationNames != null) {
            if (unsecure) {
                resources = relationService.populateRelationsUnsecure(resources, relationNames);
            } else {
                resources = relationService.populateRelations(resources, relationNames);
            }
        }
        resources = resources.stream()
                .map(resource -> mapperService.filterFields(query.getFields(), resource))
                .collect(Collectors.toList());
        return Page.<C>builder()
                .data(resources)
                .limit(query.getLimit())
                .offset(query.getOffset())
                .hasNext(query.getLimit() != null && resources.size() >= query.getLimit())
                .build();
    }

    protected List<E> asAllList(List<E> resources, Query query) {
        var relationNames = query.getRelations();
        if (relationNames != null) {
            relationService.populateRelations(resources, relationNames);
        }
        return resources.stream()
                .map(resource -> mapperService.filterFields(query.getFields(), resource))
                .collect(Collectors.toList());
    }

    public Page<SearchDto> search(Query query) {
        // Add a filter to remove resources with type >= 1000
        query.getFilter().addCriteria(FilterCriteria.builder()
                .field("resource_type")
                .operator(FilterCriteria.Operator.LESSER)
                .value("1000")
                .build());
        query.getFilter().addCriteria(FilterCriteria.builder()
                .field("link_type")
                .operator(FilterCriteria.Operator.EQUALS)
                .value("0")
                .build());
        var resources = resourceRepository.search(query);

        // map resources to List of searchDto
        var dtos = resources.stream()
                .map(resource -> SearchDto.builder()
                        .uid(resource.getUid())
                        .label(resource.getLabel())
                        .resourceType(resource.getResourceType())
                        .tenantUid(resource.getTenantId() != null ? Resource.toUid(resource.getTenantId()) : null)
                        .tenantLabel(resource.getTenantLabel())
                        .schema(resource.getSchemaLabel())
                        .build())
                .toList();

        return Page.<SearchDto>builder()
                .data(dtos)
                .limit(query.getLimit())
                .offset(query.getOffset())
                .hasNext(query.getLimit() != null && resources.size() >= query.getLimit())
                .build();
    }

    @SuppressWarnings("unchecked")
    public U loadRequestRelations(U upsertRequest)
            throws IllegalArgumentException, IllegalAccessException {
        var relationFields = ResourceRegistry.getRelations(upsertRequest.getClass());
        for (var relationField : relationFields) {
            relationField.getField().setAccessible(true);
            if (relationField.isMultiple()) {
                var relations = (List<Resource>) relationField.getField().get(upsertRequest);

                var relationEntities = new ArrayList<Resource>();
                if (relations != null) {
                    for (var relation : relations) {
                        var relationEntity = getRelationEntity(upsertRequest, relationField, relation);
                        relationEntities.add(relationEntity);
                    }
                }
                relationField.getField().set(upsertRequest, relationEntities);
            } else {
                var relation = (Resource) relationField.getField().get(upsertRequest);
                if (relation != null) {
                    var relationEntity = getRelationEntity(upsertRequest, relationField, relation);
                    relationField.getField().set(upsertRequest, relationEntity);
                } else {
                    relationField.getField().set(upsertRequest, null);
                }
            }
        }

        return upsertRequest;
    }

    public MapperService getMapperService() {
        return mapperService;
    }

    protected void audit(E newResource, E oldResource, Action action, boolean status, boolean unsecure) {
        // Default implementation does nothing
    }

    private Resource getRelationEntity(UpsertRequest upsertRequest, ResourceField relationField,
            Resource relation) throws IllegalArgumentException, IllegalAccessException {
        if (relation != null) {
            Resource relationEntity = null;
            if (relation.getId() != null && requestRelationResolvers != null) {
                for (var resolver : requestRelationResolvers) {
                    relationEntity = resolver.resolve(upsertRequest, relationField, relation);
                    if (relationEntity != null) {
                        return relationEntity;
                    }
                }
            }
            if (relation.getId() != null) {
                relationEntity = resourceRepository.getById(relation.getId(), relationField.getRelationClass());
            } else if (relation.getLabel() != null) {
                relationEntity = resourceRepository.getByLabel(relation.getLabel(), upsertRequest.getTenant(),
                        relationField.getRelationClass());
            }
            if (relationEntity == null) {
                throw new BusinessException("RESOURCE_NOT_FOUND",
                        "Cannot find resource with tenant" + upsertRequest.getTenant() + ", schema "
                                + relationField.getType() + " and label " + relation.getLabel());
            }
            return relationEntity;
        }
        return null;
    }

}
