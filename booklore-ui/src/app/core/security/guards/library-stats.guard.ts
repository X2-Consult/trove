import {permissionGuard} from './permission.guard';

/** Library statistics: admins and users who can view them. */
export const LibraryStatsGuard = permissionGuard(permissions => permissions.admin || permissions.canAccessLibraryStats);
