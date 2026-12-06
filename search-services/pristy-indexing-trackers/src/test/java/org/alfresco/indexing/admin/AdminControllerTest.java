/*-
 * #%L
 * Pristy Indexing Trackers
 * %%
 * Copyright (C) 2026 Jeci SARL - https://jeci.fr
 * %%
 * This file is part of the Pristy software, developed by Jeci SARL.
 * 
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * 
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 * 
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 * #L%
 */
package org.alfresco.indexing.admin;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import org.junit.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * Checks that {@link AdminController} hands its request parameters to {@link AdminService}.
 */
public class AdminControllerTest
{
    private final AdminService adminService = mock(AdminService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AdminController(adminService)).build();

    @Test
    public void removeCoreKeepsTheFilesByDefault() throws Exception
    {
        when(adminService.removeCore(any(), any(), anyBoolean())).thenReturn(Map.of("status", "ok"));

        mvc.perform(post("/api/admin/remove-core").param("coreName", "alfresco-2026-11-30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"));

        verify(adminService).removeCore(eq("alfresco-2026-11-30"), isNull(), eq(false));
    }

    @Test
    public void removeCoreForwardsDeleteFiles() throws Exception
    {
        when(adminService.removeCore(any(), any(), anyBoolean())).thenReturn(Map.of("status", "ok"));

        mvc.perform(post("/api/admin/remove-core")
                .param("coreName", "alfresco-2026-11-30")
                .param("deleteFiles", "true"))
                .andExpect(status().isOk());

        verify(adminService).removeCore(eq("alfresco-2026-11-30"), isNull(), eq(true));
    }

    @Test
    public void newCoreNeedsNoStoreRef() throws Exception
    {
        when(adminService.newCore(any(), any(), any())).thenReturn(Map.of("status", "ok"));

        mvc.perform(post("/api/admin/new-core")
                .param("coreName", "alfresco-2026-11-30")
                .param("template", "rerank"))
                .andExpect(status().isOk());

        verify(adminService).newCore(eq("alfresco-2026-11-30"), isNull(), eq("rerank"));
    }
}
