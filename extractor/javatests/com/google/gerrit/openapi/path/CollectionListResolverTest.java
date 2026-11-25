// Copyright (C) 2026 The Android Open Source Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
// http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

package com.google.gerrit.openapi.path;

import com.google.gerrit.openapi.analyze.QueryParamExtractor;
import com.google.gerrit.openapi.analyze.ResponseInferencer;
import com.google.gerrit.openapi.analyze.ViewAnalyzer;
import com.google.gerrit.openapi.dto.ResponseFacts;
import com.google.gerrit.openapi.parse.SourceIndex;
import com.google.gerrit.openapi.parse.SourceIndex.ClassInfo;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Exercises collection dispatch without compiling the parse-only fixture sources. */
public final class CollectionListResolverTest {
  public static void main(String[] args) throws Exception {
    Path dir = Files.createTempDirectory("collection-list-test");
    List<Path> sources = new ArrayList<>();
    for (String type : List.of("RestView", "RestReadView")) {
      Path source = dir.resolve(type + ".java");
      Files.writeString(
          source,
          "package com.google.gerrit.extensions.restapi; public interface " + type + "<R> {}");
      sources.add(source);
    }
    Path views = dir.resolve("Views.java");
    Files.writeString(
        views,
        """
        package example;
        import com.google.gerrit.extensions.restapi.RestView;
        import com.google.gerrit.extensions.restapi.RestReadView;
        import org.kohsuke.args4j.Option;
        class ListChecks implements RestReadView<Resource> {
          @Option(name = "-o") void addOption(ListChecksOption option) {}
          @Option(name = "-O") void setOptionFlagsHex(String flags) {}
          public Response<ImmutableList<CheckInfo>> apply(Resource resource) {
            return Response.ok(null);
          }
        }
        interface CustomView extends RestReadView<Resource> {}
        """);
    sources.add(views);
    List<String> returnTypes =
        List.of(
            "RestView<Resource>",
            "RestReadView<Resource>",
            "com.google.gerrit.extensions.restapi.RestReadView<Resource>",
            "ListChecks");
    for (int i = 0; i < returnTypes.size(); i++) {
      Path source = dir.resolve("Collection" + i + ".java");
      Files.writeString(
          source,
          """
          package example;
          import com.google.gerrit.extensions.restapi.RestView;
          import com.google.gerrit.extensions.restapi.RestReadView;
          class Collection%d {
            private ListChecks listChecks;
            public %s list() { return listChecks; }
          }
          """
              .formatted(i, returnTypes.get(i)));
      sources.add(source);
    }
    Path other = dir.resolve("OtherCollections.java");
    Files.writeString(
        other,
        """
        package example;
        import com.google.gerrit.extensions.restapi.RestReadView;
        class ProviderCollection {
          private Provider<ListChecks> provider;
          public RestReadView<Resource> list() { return provider.get(); }
        }
        class LocalCollection {
          public RestReadView<Resource> list() { ListChecks view = null; return view; }
        }
        class NewCollection {
          public RestReadView<Resource> list() { return new ListChecks(); }
        }
        class BranchCollection {
          private ListChecks listChecks;
          public RestReadView<Resource> list() {
            if (query) { return listChecks; }
            return new ListChecks();
          }
        }
        class UnsupportedCollection {
          public RestReadView<Resource> list() { throw new UnsupportedOperationException(); }
        }
        class CustomCollection {
          public CustomView list() { return null; }
        }
        """);
    sources.add(other);

    SourceIndex index = new SourceIndex();
    index.parse(sources, System.err);
    CollectionListResolver resolver = new CollectionListResolver(index::resolveClass);
    QueryParamExtractor params = new QueryParamExtractor(index::resolveClass);
    ViewAnalyzer analyzer = new ViewAnalyzer(index::resolveClass);
    for (String name :
        List.of(
            "Collection0",
            "Collection1",
            "Collection2",
            "Collection3",
            "ProviderCollection",
            "LocalCollection",
            "NewCollection")) {
      ClassInfo collection = index.byFqcn().get("example." + name);
      CollectionListResolver.Result result = resolver.resolve(collection);
      equal(
          name + " view", "example.ListChecks", result.view() == null ? null : result.view().fqcn);
      equal(name + " all views", List.of(result.view()), resolver.resolveAllViews(collection));
      equal(
          name + " options",
          List.of("-O", "-o"),
          params.rows(result.view()).stream().map(p -> p.get("name")).toList());
      ListOptionCoverage coverage = new ListOptionCoverage(resolver, params);
      coverage.check(name, collection, params.rows(result.view()));
      try {
        coverage.check(name, collection, List.of());
        throw new AssertionError(name + ": missing query options were accepted");
      } catch (IllegalStateException expected) {
        // Resolving the real view must also make the coverage guard detect dropped options.
      }
      ResponseFacts response = new ResponseInferencer().infer(analyzer.analyze(result.view()));
      equal(name + " response", "ImmutableList<CheckInfo>", response.type());
      equal(name + " status", "200", response.status());
      equal(name + " resolved response", false, response.needsOverride());
    }
    ClassInfo branching = index.byFqcn().get("example.BranchCollection");
    equal("conditional response remains unresolved", null, resolver.resolve(branching).view());
    equal(
        "conditional query views",
        List.of(index.byFqcn().get("example.ListChecks")),
        resolver.resolveAllViews(branching));
    ClassInfo unsupported = index.byFqcn().get("example.UnsupportedCollection");
    equal("unsupported response", null, resolver.resolve(unsupported).view());
    equal("unsupported query views", List.of(), resolver.resolveAllViews(unsupported));
    ClassInfo custom = index.byFqcn().get("example.CustomCollection");
    equal("custom covariant interface", "example.CustomView", resolver.resolve(custom).view().fqcn);
    System.err.println("CollectionListResolverTest: OK");
  }

  private static void equal(String what, Object expected, Object actual) {
    if (!Objects.equals(expected, actual)) {
      throw new AssertionError(what + ": expected " + expected + ", got " + actual);
    }
  }

  private CollectionListResolverTest() {}
}
