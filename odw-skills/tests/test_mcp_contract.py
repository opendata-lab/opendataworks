"""Guard executable skill recipes when the built-in MCP input contract changes."""
import json
import re
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[2]
LEGACY_DATAX_FIELDS = ('targetDatasourceName', 'sourceTable', 'targetTable', 'columnMapping')
LEGACY_DATAX_COLUMNS = ('target_datasource_name', 'source_table', 'target_table', 'column_mapping')


def test_skill_recipes_use_current_publish_and_argument_contract():
    for name in ('opendataworks-data-dev', 'opendataworks-platform-tools'):
        for path in (ROOT / 'odw-skills' / name).rglob('*.md'):
            text = path.read_text()
            assert 'preview_token' not in text, path
            assert 'preview token' not in text, path
            assert '不要添加 description' not in text, path
            for key in ('workflow_id', 'task_id', 'input_table_ids', 'output_table_ids', 'timeout_seconds'):
                assert not re.search(r'\b' + key + r'\b', text), (path, key)
            assert not re.search(r'\b(?:title|summary)\?:', text), path
    policy = json.loads((ROOT / 'odw-skills/opendataworks-data-dev/assets/dev-policies.json').read_text())
    assert policy['publish']['confirmDiff_default'] is False
    assert policy['publish']['revalidate_at_execution'] is True


def test_tool_schemas_register_all_tools_without_legacy_wrapper():
    tools = json.loads((ROOT / 'backend/mcp-server/src/main/resources/mcp/tools.json').read_text())
    assert len({tool['name'] for tool in tools}) == 24
    assert len({tool['title'] for tool in tools}) == len(tools)
    for tool in tools:
        assert re.fullmatch(r'[一-龯]{2,6}', tool['title']), tool['name']
        schema = tool['inputSchema']
        assert schema['additionalProperties'] is False
        if tool['name'] == 'odw_list_my_spaces':
            assert 'spaceId' not in schema['properties']
            continue
        assert schema['properties']['spaceId']['type'] == 'integer'
        assert schema['properties']['spaceId']['minimum'] == 1
        assert 'spaceId' in schema['required']
        assert 'params' not in schema['properties']
        assert 'preview_token' not in json.dumps(schema)
        assert not re.search(r'\b(?:table_id|field_id|field_name|input_tableIds|output_tableIds)\b', json.dumps(tool))
        assert '$ref' not in json.dumps(schema)
        assert all('_' not in key for key in schema['properties'])


def test_task_tool_schemas_support_seatunnel_sync_config_and_drop_datax():
    tools = {
        tool['name']: tool
        for tool in json.loads((ROOT / 'backend/mcp-server/src/main/resources/mcp/tools.json').read_text())
    }
    for tool_name in ('odw_create_task', 'odw_update_task'):
        schema = tools[tool_name]['inputSchema']
        task_props = schema['properties']['task']['properties']
        for legacy in LEGACY_DATAX_FIELDS:
            assert legacy not in task_props, (tool_name, legacy)
        assert 'syncConfigJson' not in task_props, tool_name

        sync_cfg = task_props['syncConfig']
        assert sync_cfg['type'] == 'object'
        assert sync_cfg['additionalProperties'] is False
        assert sync_cfg['required'] == ['source', 'target']

        src = sync_cfg['properties']['source']
        assert src['additionalProperties'] is False
        assert src['required'] == ['datasource', 'table']
        assert set(src['properties']) == {'datasource', 'table', 'where'}

        tgt = sync_cfg['properties']['target']
        assert tgt['additionalProperties'] is False
        assert tgt['required'] == ['datasource', 'table', 'writeMode']
        assert tgt['properties']['writeMode']['enum'] == ['append', 'upsert', 'overwrite']
        assert set(tgt['properties']) == {'datasource', 'table', 'writeMode', 'partitionColumn', 'primaryKeys'}

        cols = sync_cfg['properties']['columns']['items']
        assert cols['additionalProperties'] is False
        assert cols['required'] == ['source', 'target']

        settings = sync_cfg['properties']['settings']
        assert settings['additionalProperties'] is False
        assert settings['properties']['parallelism']['minimum'] == 1
        assert settings['properties']['batchSize']['minimum'] == 1

    create_schema = tools['odw_create_task']['inputSchema']
    assert create_schema['required'] == ['spaceId', 'task']
    assert 'SEATUNNEL' in create_schema['if']['properties']['task']['properties']['dolphinNodeType']['pattern'].upper() or (
        re.match(create_schema['if']['properties']['task']['properties']['dolphinNodeType']['pattern'], 'SEATUNNEL')
    )
    assert create_schema['then']['properties']['task']['required'] == ['syncConfig']
    non_seatunnel = create_schema['else']
    assert non_seatunnel['required'] == ['inputTableIds']
    sql_pattern = non_seatunnel['if']['properties']['task']['properties']['dolphinNodeType']['pattern']
    assert re.fullmatch(sql_pattern, ' sql ')
    assert not any(re.fullmatch(sql_pattern, kind) for kind in ('SHELL', 'PYTHON'))
    assert non_seatunnel['then']['required'] == ['outputTableIds']
    assert non_seatunnel['then']['properties']['outputTableIds']['minItems'] == 1
    assert 'minItems' not in create_schema['properties']['outputTableIds']

    update_schema = tools['odw_update_task']['inputSchema']
    assert update_schema['required'] == ['spaceId', 'taskId', 'task']
    assert 'if' not in update_schema
    assert 'minItems' not in update_schema['properties']['outputTableIds']

    for tool_name in ('odw_create_task', 'odw_update_task'):
        ds_desc = tools[tool_name]['inputSchema']['properties']['task']['properties']['datasourceName'].get('description', '')
        assert '空间' in ds_desc and 'spaceDatasourceId' in ds_desc, (tool_name, ds_desc)

    fields_md = (ROOT / 'odw-skills/opendataworks-data-dev/reference/10-task-fields.md').read_text()
    recipes_md = (ROOT / 'odw-skills/opendataworks-data-dev/reference/30-tool-recipes.md').read_text()
    assert '当前空间的数据源名称' in fields_md
    assert '当前空间的数据源名称' in recipes_md
    assert 'Shell/Python 可以省略 `outputTableIds` 或传 `[]`' in recipes_md
    assert 'SQL 输出至少保留一个' in fields_md


def test_data_dev_skill_docs_and_examples_cover_batch_sync():
    skill_md = (ROOT / 'odw-skills/opendataworks-data-dev/SKILL.md').read_text()
    fields_md = (ROOT / 'odw-skills/opendataworks-data-dev/reference/10-task-fields.md').read_text()
    recipes_md = (ROOT / 'odw-skills/opendataworks-data-dev/reference/30-tool-recipes.md').read_text()

    for doc_name, text in (('SKILL.md', skill_md), ('10-task-fields.md', fields_md), ('30-tool-recipes.md', recipes_md)):
        assert 'SEATUNNEL' in text, doc_name
        assert 'syncConfig' in text, doc_name
        assert 'biz_date' in text, doc_name
        assert 'ODW_' in text, doc_name
        assert 'DUPLICATE' in text, doc_name
        assert 'Unique Key' in text, doc_name
        assert '分区列' in text, doc_name
        assert '暂未开放' not in text, doc_name
        assert '仅开放 `append`' not in text, doc_name
        for legacy in LEGACY_DATAX_FIELDS:
            assert legacy not in text, (doc_name, legacy)

    # Parse YAML batch-sync example from 10-task-fields.md
    yaml_blocks = re.findall(r'```yaml\n(.*?)```', fields_md, flags=re.DOTALL)
    assert yaml_blocks, 'expected YAML syncConfig example in 10-task-fields.md'
    parsed_yaml = yaml.safe_load(yaml_blocks[0])
    assert parsed_yaml['source']['datasource'] == 'mysql_order'
    assert parsed_yaml['source']['table'] == 'shop.orders'
    assert parsed_yaml['target']['datasource'] == 'doris_dw'
    assert parsed_yaml['target']['writeMode'] == 'append'
    assert 'tableId' not in json.dumps(parsed_yaml)
    assert parsed_yaml['settings']['parallelism'] >= 1
    assert parsed_yaml['settings']['batchSize'] >= 1

    # Parse JSON SEATUNNEL task & workflow recipes from 30-tool-recipes.md
    json_blocks = re.findall(r'```json\n(.*?)```', recipes_md, flags=re.DOTALL)
    assert len(json_blocks) >= 3, 'expected at least 2 task JSON examples and 1 workflow JSON example in 30-tool-recipes.md'
    parsed_examples = []
    for raw in json_blocks:
        cleaned = '\n'.join(line for line in raw.splitlines() if not line.lstrip().startswith('//'))
        parsed_examples.append(json.loads(cleaned))

    template = json.loads((ROOT / 'odw-skills/opendataworks-data-dev/assets/task-template.json').read_text())
    assert {'spaceId', 'task', 'inputTableIds', 'outputTableIds'} <= template.keys()
    assert all(ex.get('spaceId') == 7 for ex in parsed_examples if 'task' in ex or 'workflow' in ex)
    task_examples = [ex for ex in parsed_examples if 'task' in ex]
    assert len(task_examples) >= 2, 'expected at least 2 JSON batch-sync task examples in 30-tool-recipes.md'
    for example in task_examples:
        task = example['task']
        assert task['dolphinNodeType'] == 'SEATUNNEL'
        assert 'syncConfig' in task
        assert 'inputTableIds' not in example
        assert 'outputTableIds' not in example
        assert 'tableId' not in json.dumps(task['syncConfig'])
        target = task['syncConfig']['target']
        mode = target['writeMode']
        if mode == 'overwrite':
            assert 'primaryKeys' not in target, example
            part_col = target.get('partitionColumn')
            assert isinstance(part_col, str) and part_col.strip(), example
            if 'columns' in task['syncConfig']:
                assert any(
                    col.get('source') == part_col and col.get('target') == part_col
                    for col in task['syncConfig']['columns']
                ), example
        elif mode == 'append':
            assert 'partitionColumn' not in target, example
            assert 'primaryKeys' not in target, example
        elif mode == 'upsert':
            assert 'partitionColumn' not in target, example
            assert target.get('primaryKeys'), example
    modes = {ex['task']['syncConfig']['target']['writeMode'] for ex in task_examples}
    assert {'append', 'overwrite'}.issubset(modes)
    doris_overwrite_examples = [
        ex for ex in task_examples
        if ex['task']['syncConfig']['target']['datasource'] == 'doris_dw'
        and ex['task']['syncConfig']['target']['writeMode'] == 'overwrite'
        and ex['task']['syncConfig']['target'].get('partitionColumn')
    ]
    assert doris_overwrite_examples, 'expected a Doris target overwrite example in 30-tool-recipes.md'
    assert any('columns' in ex['task']['syncConfig'] for ex in doris_overwrite_examples), (
        'expected explicit columns mapping partitionColumn in Doris overwrite example'
    )

    # Verify design doc YAML overwrite example is also valid (no primaryKeys, maps partitionColumn)
    design_md = (ROOT / 'docs/design/2026-11-30-seatunnel-batch-sync-design.md').read_text()
    design_yaml_blocks = re.findall(r'```yaml\n(.*?)```', design_md, flags=re.DOTALL)
    assert design_yaml_blocks, 'expected YAML syncConfig example in design doc'
    design_example = yaml.safe_load(design_yaml_blocks[0])
    assert design_example['target']['writeMode'] == 'overwrite'
    assert 'primaryKeys' not in design_example['target']
    design_part_col = design_example['target']['partitionColumn']
    assert design_part_col == 'biz_date'
    assert any(
        col.get('source') == design_part_col and col.get('target') == design_part_col
        for col in design_example['columns']
    ), design_example

    # Verify workflow.globalParams recipe example matches tools.json schema type ("string")
    tools = {
        t['name']: t
        for t in json.loads((ROOT / 'backend/mcp-server/src/main/resources/mcp/tools.json').read_text())
    }
    for wf_tool in ('odw_create_workflow', 'odw_update_workflow'):
        gp_schema = tools[wf_tool]['inputSchema']['properties']['workflow']['properties']['globalParams']
        assert gp_schema['type'] == 'string', (wf_tool, gp_schema)

    workflow_examples = [ex for ex in parsed_examples if 'workflow' in ex and 'globalParams' in ex['workflow']]
    assert workflow_examples, 'expected a workflow JSON example with globalParams in 30-tool-recipes.md'
    for wf_ex in workflow_examples:
        global_params = wf_ex['workflow']['globalParams']
        assert isinstance(global_params, str), (
            'workflow.globalParams in 30-tool-recipes.md must be a JSON string matching tools.json schema'
        )
        parsed_gp = json.loads(global_params)
        assert isinstance(parsed_gp, list) and parsed_gp
        assert any(
            item.get('prop') == 'biz_date' and item.get('direct') == 'IN' and item.get('type') == 'VARCHAR'
            for item in parsed_gp
        ), parsed_gp


def test_business_knowledge_ontology_replaces_datax_with_sync_config():
    ontology_md = (ROOT / 'odw-skills/opendataworks-business-knowledge/reference/30-ontology.md').read_text()
    ontology_json_path = ROOT / 'odw-skills/opendataworks-business-knowledge/assets/ontology.json'
    ontology_raw = ontology_json_path.read_text()
    ontology = json.loads(ontology_raw)

    for text in (ontology_md, ontology_raw):
        assert 'DataX' not in text
        for legacy_col in LEGACY_DATAX_COLUMNS:
            assert legacy_col not in text, legacy_col
        assert 'sync_config_json' in text
        assert 'table_task_relation' in text
        assert 'data_lineage' in text

    task_entity = next(
        obj
        for obj in ontology['object_types']
        if any(src.get('table') == 'opendataworks.data_task' for src in obj.get('physical_sources', []))
    )
    col_map = {item['column']: item['meaning'] for item in task_entity['properties']}
    assert 'sync_config_json' in col_map
    assert 'SEATUNNEL' in col_map['dolphin_node_type']
    for legacy_col in LEGACY_DATAX_COLUMNS:
        assert legacy_col not in col_map

    rule = next(r for r in ontology['semantic_rules'] if r['id'] == 'task_sql_priority')
    assert 'sync_config_json' in rule['description']
    assert 'table_task_relation' in rule['description']
    assert 'data_lineage' in rule['description']
