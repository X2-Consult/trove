import {permissionGuard} from './permission.guard';

/**
 * The metadata manager: admins and users who can bulk-edit metadata, which its merges, renames and
 * deletes need on the server.
 */
export const MetadataManagerGuard = permissionGuard(permissions => permissions.admin || permissions.canBulkEditMetadata);
