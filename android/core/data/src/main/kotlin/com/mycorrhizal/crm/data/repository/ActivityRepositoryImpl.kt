package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CachedActivity
import com.mycorrhizal.crm.data.local.CachedActivityDao
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.ContactActivitiesPage
import com.mycorrhizal.crm.model.network.ActivitiesPage
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityImage
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.AddContactToActivitiesResponse
import com.mycorrhizal.crm.model.network.AddToActivityStatus
import com.mycorrhizal.crm.network.ApiClient
import javax.inject.Inject

/**
 * Online-first activity access. Writes go to the server; successful responses
 * are mirrored into the Room cache. Reads are not cached-offline in Phase 2
 * (the activities list is always fetched), but the mirror keeps the table warm
 * for a later timeline phase.
 */
class ActivityRepositoryImpl @Inject constructor(
    private val apiClient: ApiClient,
    private val dao: CachedActivityDao,
    private val guard: CacheSessionGuard
) : ActivityRepository {

    override suspend fun listForContact(
        contactId: Int,
        cursor: String?,
        limit: Int?,
        search: String?,
        fromDate: String?,
        toDate: String?
    ): Result<ContactActivitiesPage> {
        val epoch = guard.epoch()
        val result = apiClient.listContactActivities(
            contactId,
            cursor,
            limit,
            search,
            fromDate,
            toDate
        )
        val response = result.getOrNull()
        if (response != null) {
            guard.writeIfCurrent(epoch) {
                dao.upsertAll(response.activities.map { it.toCached() })
            }
        }
        return result.map { response ->
            ContactActivitiesPage(
                activities = response.activities,
                nextCursor = response.nextCursor
            )
        }
    }

    override suspend fun listAll(
        cursor: String?,
        limit: Int?,
        search: String?
    ): Result<ActivitiesPage> {
        val epoch = guard.epoch()
        val result = apiClient.listActivities(
            cursor = cursor,
            limit = limit,
            includeContacts = true,
            search = search,
            sortByDate = true
        )
        result.getOrNull()?.let { page ->
            guard.writeIfCurrent(epoch) { dao.upsertAll(page.activities.map { it.toCached() }) }
        }
        return result
    }

    override suspend fun get(id: Int): Result<Activity> = apiClient.getActivity(id)

    override suspend fun create(input: ActivityInput, idempotencyKey: String?): Result<Activity> {
        val epoch = guard.epoch()
        val result = apiClient.createActivity(input, idempotencyKey)
        result.getOrNull()?.let { mirrorCreated(it, epoch) }
        return result
    }

    override suspend fun mirrorCreated(activity: Activity, epoch: Long) {
        guard.writeIfCurrent(epoch) { dao.upsert(activity.toCached()) }
    }

    override suspend fun update(id: Int, input: ActivityInput, revision: Int?): Result<Activity> {
        val epoch = guard.epoch()
        val result = apiClient.updateActivity(id, input, revision)
        result.getOrNull()?.let { guard.writeIfCurrent(epoch) { dao.upsert(it.toCached()) } }
        return result
    }

    override suspend fun delete(id: Int, revision: Int?): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.deleteActivity(id, revision)
        if (result.isSuccess) guard.writeIfCurrent(epoch) { dao.deleteById(id) }
        return result
    }

    override suspend fun addContactToActivities(
        contactId: Int,
        activityIds: List<Int>
    ): Result<AddContactToActivitiesResponse> {
        val epoch = guard.epoch()
        val result = apiClient.addContactToActivities(contactId, activityIds)
        result.getOrNull()?.results
            ?.filter { it.outcome == AddToActivityStatus.ADDED }
            ?.let { added ->
                guard.writeIfCurrent(epoch) { added.forEach { dao.deleteById(it.activityId) } }
            }
        return result
    }

    private fun Activity.toCached(): CachedActivity = CachedActivity(
        id = id,
        title = title,
        description = description,
        location = location,
        date = date,
        type = type,
        deleted = deleted
    )
    override suspend fun listImages(activityId: Int): Result<List<ActivityImage>> =
        apiClient.listActivityImages(activityId).map { it.images }

    override suspend fun uploadImage(
        activityId: Int,
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ): Result<ActivityImage> = apiClient.uploadActivityImage(activityId, fileName, mimeType, bytes)

    override suspend fun deleteImage(activityId: Int, imageId: Int): Result<Unit> =
        apiClient.deleteActivityImage(activityId, imageId)

    override suspend fun setImageSensitivity(
        activityId: Int,
        imageId: Int,
        sensitivity: String
    ): Result<ActivityImage> = apiClient.patchActivityImageSensitivity(
        activityId,
        imageId,
        sensitivity
    )
}
