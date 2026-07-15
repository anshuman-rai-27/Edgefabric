package com.epam.edgefabric.cache_node_service.controller;

import com.epam.edgefabric.cache_node_service.service.CacheService;
import org.springframework.ui.Model;
import lombok.Getter;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Getter
@Controller
public class CacheViewController {

    private final CacheService cacheService;

    public CacheViewController(CacheService cacheService) {
        this.cacheService = cacheService;
    }

    @GetMapping("/")
    public String home(Model model) {
        model.addAttribute("store", cacheService.getStore());
        return "home";
    }

}
